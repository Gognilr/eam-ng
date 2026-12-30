package com.plant.eam.hazard.app;

import static com.plant.eam.hazard.api.HazardModel.*;
import static com.plant.eam.hazard.api.PreventionModel.*;
import static com.plant.eam.hazard.app.HazardAccess.*;
import static com.plant.eam.hazard.app.PreventionStore.*;
import static com.plant.eam.hazard.domain.GovernanceRules.*;

import com.plant.eam.approval.api.*;
import com.plant.eam.audit.api.*;
import com.plant.eam.common.*;
import com.plant.eam.common.api.*;
import com.plant.eam.common.security.*;
import com.plant.eam.config.api.*;
import com.plant.eam.notify.api.*;
import com.plant.eam.rule.api.*;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.*;
import org.springframework.transaction.annotation.*;
import org.springframework.transaction.support.*;
import tools.jackson.databind.*;

@Service
@Transactional
@NoDataScope(reason = "外部检查需管理权限，问题由原件逐条核权，不得按可见子集生成整份报告")
public class HazardAdministration {
    private final PreventionStore s;
    private final HazardService intake;
    private final HazardAccess access;
    private final JdbcTemplate db;
    private final PreventionLedger ledger;

    HazardAdministration(PreventionStore s, HazardService intake, PreventionLedger ledger) {
        this.s = s;
        this.intake = intake;
        access = s.access;
        db = s.db;
        this.ledger = ledger;
    }

    public HazardTools tools(boolean mobile) {
        var actor = access.actor(mobile);
        if (!access.has(actor, VIEW) && !access.has(actor, REPORT)) throw denied();
        var a = new ArrayList<String>();
        boolean act = s.status.isEnabled(ACT);
        boolean config = !mobile && access.has(actor, CONFIG);
        boolean ext = !mobile && access.has(actor, EXT) && access.has(actor, VIEW);
        if (config) a.add("edit-criteria");
        if (ext) a.add("create-inspection");
        if (!mobile && access.has(actor, RANK) && access.has(actor, VIEW)) {
            a.add("rankings");
            if (act && access.has(actor, RATE)) a.add("generate-ranking");
        }
        if (!mobile && s.status.isEnabled(RISK) && access.has(actor, RISK_VIEW)) a.add("risk");
        List<VisitView> visits =
                ext
                        ? db
                                .queryForList(
                                        "select id from hazard.ext_inspection order by created_at desc",
                                        UUID.class)
                                .stream()
                                .filter(id -> allVisible(actor, id))
                                .map(id -> visit(actor, id))
                                .toList()
                        : List.of();
        return new HazardTools(
                a,
                config || access.has(actor, CONFIRM)
                        ? db.query(
                                """
            select code,content,standard_version,enabled,version from hazard.major_criteria where enabled or ? order by code
            """,
                                (q, n) ->
                                        new Criterion(
                                                q.getString(1),
                                                q.getString(2),
                                                q.getString(3),
                                                q.getBoolean(4),
                                                q.getInt(5)),
                                config)
                        : List.of(),
                act && access.has(actor, RATE) ? intake.options("ACT_LEVEL") : List.of(),
                access.has(actor, VIEW) ? intake.options("VIOLATION_BEHAVIOR") : List.of(),
                ledger.mine(actor.userId()),
                visits);
    }

    public UUID criterion(UUID key, Criterion c) {
        var actor = s.actor(false, CONFIG);
        check(text(c.code()).matches("[A-Z0-9_-]{1,40}") && !text(c.standard()).isBlank());
        if (c.enabled()) check(!c.standard().contains("待核"));
        text(c.content());
        s.guard(actor, CONFIG, () -> {});
        return s.once(
                key,
                actor,
                "criterion",
                c,
                () -> {
                    if (c.version() == null)
                        return db.queryForObject(
                                """
                insert into hazard.major_criteria(code,content,standard_version,enabled,created_by) values(?,?,?,?,?) returning id
                """,
                                UUID.class,
                                c.code(),
                                c.content(),
                                c.standard(),
                                c.enabled(),
                                actor.userId());
                    return db
                            .queryForList(
                                    """
                update hazard.major_criteria set content=?,standard_version=?,enabled=?,updated_at=?,updated_by=?,version=version+1
                where code=? and version=? and (not ? or enabled or content<>? or standard_version not like '%待核%') returning id
                """,
                                    UUID.class,
                                    c.content(),
                                    c.standard(),
                                    c.enabled(),
                                    s.now(),
                                    actor.userId(),
                                    c.code(),
                                    c.version(),
                                    c.enabled(),
                                    c.content())
                            .stream()
                            .findFirst()
                            .orElseThrow(HazardAccess::changed);
                });
    }

    private List<UUID> issues(UUID id) {
        return db.queryForList(
                "select id from hazard.hazard where ext_id=? order by id", UUID.class, id);
    }

    private boolean allVisible(UserPrincipal actor, UUID id) {
        var keys = issues(id);
        if (keys.isEmpty())
            return !db.queryForList(
                            """
            select id from hazard.ext_inspection where id=? and created_by=?
            """,
                            UUID.class,
                            id,
                            actor.userId())
                    .isEmpty();
        return keys.stream().allMatch(key -> access.visible(actor, key));
    }

    private VisitView visit(UserPrincipal p, UUID id) {
        if (!access.has(p, VIEW) || !access.has(p, EXT) || !allVisible(p, id)) throw missing();
        var keys = issues(id);
        if (keys.stream().anyMatch(key -> !access.visible(p, key))) throw missing();
        return db
                .query(
                        "select visit,version,status from hazard.ext_inspection where id=?",
                        (q, n) -> {
                            var state = q.getString(3);
                            var actions = new ArrayList<String>();
                            if ("OPEN".equals(state)) {
                                if (access.has(p, REPORT)) actions.add("add-issue");
                                if (!keys.isEmpty()) actions.add("start");
                            }
                            if ("RECTIFYING".equals(state)
                                    && reportable(
                                            keys.size(),
                                            db.queryForList(
                                                    "select status from hazard.hazard where ext_id=?",
                                                    String.class,
                                                    id))) actions.add("generate-feedback");
                            if ("FEEDBACK".equals(state)) actions.add("close");
                            if ("FEEDBACK".equals(state) || "CLOSED".equals(state))
                                actions.add("feedback");
                            return new VisitView(
                                    id,
                                    s.json.readValue(q.getString(1), CheckVisit.class),
                                    q.getInt(2),
                                    state,
                                    keys,
                                    actions);
                        },
                        id)
                .stream()
                .findFirst()
                .orElseThrow(HazardAccess::missing);
    }

    public VisitView create(UUID key, CheckVisit c) {
        var actor = s.actor(false, EXT);
        text(c.title());
        text(c.organization());
        text(c.inspectors());
        text(c.reference());
        check(
                Set.of("GOVERNMENT", "GROUP", "PARK", "OTHER").contains(text(c.kind()))
                        && c.date() != null
                        && !c.date().isAfter(s.now().toLocalDate()));
        var created =
                s.once(
                        key,
                        actor,
                        "inspection",
                        c,
                        () ->
                                db.queryForObject(
                                        "insert into hazard.ext_inspection(visit,created_by) values(?::jsonb,?) returning id",
                                        UUID.class,
                                        s.encode(c),
                                        actor.userId()));
        s.guard(actor, EXT, () -> visit(actor, created));
        return visit(actor, created);
    }

    public HazardReceipt issue(UUID id, UUID key, ExternalIssue c) {
        var p = s.actor(false, EXT);
        if (!access.has(p, REPORT) || !access.has(p, VIEW)) throw denied();
        var hash = s.hash("external/" + id, c);
        var prior = intake.replay(key, p, hash);
        if (prior != null) return prior;
        db.queryForList(
                "select id from hazard.ext_inspection where id=? for update", UUID.class, id);
        var original = visit(p, id);
        original.issues().forEach(access::write);
        if (c.version() != original.version() || !original.availableActions().contains("add-issue"))
            throw changed();
        check(
                c.report().anomalyId() == null
                        && c.report().anomalyVersion() == null
                        && !c.report().draft());
        var receipt = intake.insert(p, c.report(), null, key, hash, id);
        db.update(
                "update hazard.ext_inspection set version=version+1,updated_at=?,updated_by=? where id=?",
                s.now(),
                p.userId(),
                id);
        s.guard(p, EXT, () -> visit(p, id).issues().forEach(access::write));
        return receipt;
    }

    public VisitView action(UUID id, UUID key, String action, int version) {
        var actor = s.actor(false, EXT);
        if (!Set.of("start", "generate-feedback", "close").contains(action)) throw bad();
        s.once(
                key,
                actor,
                "visit/" + action,
                List.of(id, version),
                () -> {
                    db.queryForList(
                            "select id from hazard.ext_inspection where id=? for update",
                            UUID.class,
                            id);
                    var v = visit(actor, id);
                    v.issues().forEach(access::write);
                    if (v.version() != version || !v.availableActions().contains(action))
                        throw changed();
                    String next =
                            switch (action) {
                                case "start" -> "RECTIFYING";
                                case "close" -> "CLOSED";
                                default -> "FEEDBACK";
                            };
                    if (next.equals("FEEDBACK")) {
                        var rows = new ArrayList<HazardHistory>();
                        for (var issue : v.issues()) {
                            var row = intake.get(actor, issue);
                            var history =
                                    db.query(
                                            """
                        select a.doc_version,a.action,a.stage,a.created_at,g.note,g.files
                        from hazard.intake_action a join hazard.governance_log g on a.hazard_id=g.hazard_id and a.doc_version=g.doc_version
                        where a.hazard_id=? and a.action in ('complete','add-photos','work-return','accept','evaluate-pass')
                        order by a.doc_version
                        """,
                                            (q, n) ->
                                                    new HazardTrail(
                                                            q.getInt(1),
                                                            q.getString(2),
                                                            q.getString(3),
                                                            q.getObject(4, OffsetDateTime.class),
                                                            null,
                                                            q.getString(5),
                                                            List.of(
                                                                    (UUID[])
                                                                            q.getArray(6)
                                                                                    .getArray()),
                                                            null,
                                                            null),
                                            issue);
                            var after =
                                    db.query(
                                                    "select after_ids from hazard.hazard where id=? for share",
                                                    (q, n) ->
                                                            List.of(
                                                                    (UUID[])
                                                                            q.getArray(1)
                                                                                    .getArray()),
                                                    issue)
                                            .getFirst();
                            if (!"CLOSED".equals(row.status())
                                    || row.photoIds().isEmpty()
                                    || after.isEmpty()) throw changed();
                            rows.add(
                                    new HazardHistory(
                                            row, history, List.of(), null, null, null, false, null,
                                            after));
                        }
                        check(!rows.isEmpty());
                        var feedback = new HazardFeedback(id, v.visit(), rows, s.now());
                        db.update(
                                "update hazard.ext_inspection set feedback=?::jsonb,feedback_at=? where id=?",
                                s.encode(feedback),
                                feedback.generatedAt(),
                                id);
                    }
                    db.update(
                            "update hazard.ext_inspection set status=?,version=version+1,updated_at=?,updated_by=? where id=?",
                            next,
                            s.now(),
                            actor.userId(),
                            id);
                    return id;
                });
        s.guard(actor, EXT, () -> visit(actor, id).issues().forEach(access::write));
        return visit(actor, id);
    }

    public HazardFeedback feedback(UUID id) {
        var actor = s.actor(false, EXT);
        if (!visit(actor, id).availableActions().contains("feedback")) throw missing();
        return db
                .query(
                        "select feedback from hazard.ext_inspection where id=? and feedback is not null",
                        (q, n) -> s.json.readValue(q.getString(1), HazardFeedback.class),
                        id)
                .stream()
                .findFirst()
                .orElseThrow(HazardAccess::missing);
    }
}
