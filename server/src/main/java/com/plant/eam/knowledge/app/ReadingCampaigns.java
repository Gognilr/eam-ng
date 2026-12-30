package com.plant.eam.knowledge.app;

import static com.plant.eam.knowledge.app.LibraryAccess.*;

import com.plant.eam.approval.api.*;
import com.plant.eam.audit.api.*;
import com.plant.eam.authz.api.*;
import com.plant.eam.common.*;
import com.plant.eam.common.security.*;
import com.plant.eam.config.api.*;
import com.plant.eam.file.api.*;
import com.plant.eam.iam.api.*;
import com.plant.eam.knowledge.api.*;
import com.plant.eam.knowledge.spi.ProcedureReadingSource;
import com.plant.eam.knowledge.spi.ProcedureReadingSource.Original;
import com.plant.eam.notify.api.*;
import com.plant.eam.org.api.*;
import com.plant.eam.rule.api.*;
import jakarta.validation.constraints.*;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

@Service
@Transactional
@NoDataScope(reason = "仅本人收件、原发起人统计；人员逐项核对，规程通过唯一原件提供方复核")
public class ReadingCampaigns implements ReadCampaignApi {
    private final JdbcTemplate db;
    private final LibraryAccess access;
    private final ObjectMapper json;
    private final UserQueryApi users;
    private final OrgQueryApi org;
    private final List<ProcedureReadingSource> procedures;

    public ReadingCampaigns(
            JdbcTemplate db,
            LibraryAccess access,
            ObjectMapper json,
            UserQueryApi users,
            OrgQueryApi org,
            List<ProcedureReadingSource> procedures) {
        this.db = db;
        this.access = access;
        this.json = json;
        this.users = users;
        this.org = org;
        this.procedures = procedures;
    }

    public record Assignment(
            UUID id,
            UUID sourceId,
            String title,
            String route,
            LocalDate due,
            boolean mandatory,
            OffsetDateTime openedAt,
            OffsetDateTime confirmedAt,
            List<String> availableActions) {}

    public record Pending(UUID orgId, String name) {}

    public record Progress(
            UUID id, String title, int total, int confirmed, List<Pending> pending) {}

    private Optional<Original> resolve(UUID user, String type, UUID id) {
        if ("PROC".equals(type) && procedures.size() == 1)
            return procedures
                    .getFirst()
                    .readable(user, id)
                    .filter(row -> row.route() != null && row.route().startsWith("/pm/"));
        if (!"KB_DOC".equals(type) || !access.readable(user, id, true)) return Optional.empty();
        return db
                .queryForList(
                        "select title from knowledge.document_version where id=?", String.class, id)
                .stream()
                .map(title -> new Original(title, "/knowledge/documents/" + id))
                .findFirst();
    }

    public UUID start(Start cmd) {
        var actor = access.require("read:manage");
        access.validate(cmd.audience());
        check(cmd.due() != null && !cmd.due().isBefore(access.today()));
        resolve(actor, cmd.sourceType(), cmd.sourceId()).orElseThrow(LibraryAccess::absent);
        if ("KB_DOC".equals(cmd.sourceType()) && !access.readable(actor, cmd.sourceId(), false))
            throw absent();
        var key =
                db.queryForObject(
                        """
            insert into knowledge.campaign(source_type,source_id,due,mandatory,audience,created_by)
            values(?,?,?,?,?::jsonb,?) returning id
            """,
                        UUID.class,
                        cmd.sourceType(),
                        cmd.sourceId(),
                        cmd.due(),
                        cmd.mandatory(),
                        json.writeValueAsString(cmd.audience()),
                        actor);
        int count = 0;
        for (var user : users.activeUsers()) {
            if (!access.allows(user.id(), cmd.audience())
                    || resolve(user.id(), cmd.sourceType(), cmd.sourceId()).isEmpty()) continue;
            db.update(
                    "insert into knowledge.reader(campaign_id,user_id,org_id,created_by) values(?,?,?,?)",
                    key,
                    user.id(),
                    user.orgUnitId(),
                    actor);
            access.message(user.id(), "read.assigned", "有新资料待读", null);
            count++;
        }
        if (count == 0) throw conflict();
        access.log("read.assigned", key);
        return key;
    }

    public List<Assignment> mine() {
        var user = access.actor();
        return db
                .query(
                        """
            select c.*,r.opened_at,r.confirmed_at from knowledge.campaign c join knowledge.reader r on r.campaign_id=c.id
            where r.user_id=? order by c.due desc
            """,
                        (r, n) -> {
                            UUID id = r.getObject("source_id", UUID.class);
                            if (!access.allows(user, access.audience(r.getString("audience"))))
                                return null;
                            var src = resolve(user, r.getString("source_type"), id).orElse(null);
                            if (src == null) return null;
                            var start = r.getObject("opened_at", OffsetDateTime.class);
                            var done = r.getObject("confirmed_at", OffsetDateTime.class);
                            var due = r.getObject("due", LocalDate.class);
                            return new Assignment(
                                    r.getObject("id", UUID.class),
                                    id,
                                    src.title(),
                                    src.route(),
                                    due,
                                    r.getBoolean("mandatory"),
                                    start,
                                    done,
                                    start != null && done == null && !due.isBefore(access.today())
                                            ? List.of("open", "confirm")
                                            : List.of("open"));
                        },
                        user)
                .stream()
                .filter(Objects::nonNull)
                .toList();
    }

    public UUID action(UUID key, String action) {
        var actor = access.actor();
        if (db.queryForList(
                        "select id from knowledge.reader where campaign_id=? and user_id=? for update",
                        UUID.class,
                        key,
                        actor)
                .isEmpty()) throw absent();
        var row =
                mine().stream()
                        .filter(a -> key.equals(a.id()))
                        .findFirst()
                        .orElseThrow(LibraryAccess::absent);
        if ("confirm".equals(action) && row.confirmedAt() != null) return key;
        if (!row.availableActions().contains(action)) throw conflict();
        db.update(
                """
            update knowledge.reader set opened_at=coalesce(opened_at,?),confirmed_at=case when ? then ? else confirmed_at end,
            version=version+1,updated_at=?,updated_by=? where campaign_id=? and user_id=?
            """,
                access.now(),
                "confirm".equals(action),
                access.now(),
                access.now(),
                actor,
                key,
                actor);
        access.log("read." + action, key);
        return key;
    }

    public List<Progress> statistics() {
        var actor = access.require("read:manage");
        return db
                .query(
                        "select * from knowledge.campaign where created_by=? order by created_at desc",
                        (r, n) -> {
                            var original =
                                    resolve(
                                                    actor,
                                                    r.getString("source_type"),
                                                    r.getObject("source_id", UUID.class))
                                            .orElse(null);
                            if (original == null) return null;
                            var id = r.getObject("id", UUID.class);
                            var counts =
                                    db.queryForMap(
                                            "select count(*) as total,count(confirmed_at) as done from knowledge.reader where campaign_id=?",
                                            id);
                            var pending =
                                    db
                                            .query(
                                                    "select org_id,user_id from knowledge.reader where campaign_id=? and confirmed_at is null order by org_id",
                                                    (p, i) -> {
                                                        var person =
                                                                users.user(
                                                                                p.getObject(
                                                                                        2,
                                                                                        UUID.class))
                                                                        .map(UserRef::personId)
                                                                        .orElse(null);
                                                        if (person == null
                                                                || !access.person(person))
                                                            return null;
                                                        return new Pending(
                                                                p.getObject(1, UUID.class),
                                                                org.person(person).name());
                                                    },
                                                    id)
                                            .stream()
                                            .filter(Objects::nonNull)
                                            .toList();
                            return new Progress(
                                    id,
                                    original.title(),
                                    ((Number) counts.get("total")).intValue(),
                                    ((Number) counts.get("done")).intValue(),
                                    pending);
                        },
                        actor)
                .stream()
                .filter(Objects::nonNull)
                .toList();
    }

    @org.springframework.scheduling.annotation.Scheduled(
            cron = "0 0 8 * * *",
            zone = "Asia/Shanghai")
    public void remind() {
        var day = access.today();
        db.query(
                """
            select r.id,r.user_id,r.org_id,c.due,c.audience from knowledge.reader r join knowledge.campaign c on r.campaign_id=c.id
            where c.mandatory and r.confirmed_at is null and ((c.due=? and r.reminded_at is null)
            or (c.due<? and r.escalated_at is null)) for update of r skip locked
            """,
                r -> {
                    var user = r.getObject(2, UUID.class);
                    var unit = r.getObject(3, UUID.class);
                    if (!access.allows(user, access.audience(r.getString(5)))) return;
                    if (day.equals(r.getObject(4, LocalDate.class))) {
                        access.message(user, "read.due", "宣贯今日截止", null);
                        db.update(
                                "update knowledge.reader set reminded_at=? where id=?",
                                access.now(),
                                r.getObject(1));
                    } else if (unit != null) {
                        var targets =
                                org.supervisorPost(unit).stream()
                                        .flatMap(p -> org.personsWithPost(p).stream())
                                        .flatMap(p -> users.userOfPerson(p.id()).stream())
                                        .filter(UserRef::active)
                                        .toList();
                        for (var target : targets)
                            access.message(target.id(), "read.overdue", "有宣贯逾期未确认", null);
                        if (!targets.isEmpty())
                            db.update(
                                    "update knowledge.reader set escalated_at=? where id=?",
                                    access.now(),
                                    r.getObject(1));
                    }
                },
                day,
                day);
    }
}
