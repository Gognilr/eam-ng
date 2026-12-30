package com.plant.eam.maint.app;

import static com.plant.eam.maint.app.WorkOrderService.*;

import com.plant.eam.authz.api.*;
import com.plant.eam.common.security.UserPrincipal;
import com.plant.eam.file.api.FileApi;
import com.plant.eam.maint.spi.WorkEvidence.*;
import com.plant.eam.maint.spi.WorkFactSource;
import jakarta.validation.constraints.*;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.*;

@Component
public class CompletionRecords {
    public record CompletionLog(
            @NotNull @PositiveOrZero Integer version,
            @NotNull UUID photoId,
            @NotNull OffsetDateTime shutdownStart,
            @NotNull OffsetDateTime shutdownEnd) {}

    public record WorkPhoto(UUID id, String name) {}

    public record CompletionOriginal(
            UUID id,
            UUID photoId,
            OffsetDateTime shutdownStart,
            OffsetDateTime shutdownEnd,
            long minutes,
            OffsetDateTime recordedAt) {}

    public record CompletionLogView(List<WorkPhoto> photos, CompletionOriginal current) {}

    private final JdbcTemplate db;
    private final FileApi files;

    CompletionRecords(JdbcTemplate db, FileApi files) {
        this.db = db;
        this.files = files;
    }

    private List<WorkPhoto> photos(UUID order) {
        var reports =
                new HashSet<>(
                        db.queryForList(
                                "select file_id from maint.wo_report_photo where wo_id=?",
                                UUID.class,
                                order));
        return files.forDocument("WO", order).stream()
                .filter(f -> !reports.contains(f.id()))
                .filter(
                        f ->
                                "PHOTO".equals(f.category())
                                        && f.mimeType() != null
                                        && f.mimeType().startsWith("image/"))
                .map(f -> new WorkPhoto(f.id(), f.originalName()))
                .toList();
    }

    UUID round(UUID order, int version) {
        return db
                .queryForList(
                        """
        select id from maint.wo_execution where wo_id=? and version<=? and action in ('start','accept-fail')
        order by version desc limit 1
        """,
                        UUID.class,
                        order,
                        version)
                .stream()
                .findFirst()
                .orElseThrow(() -> missing("本次执行原件"));
    }

    void save(State r, UUID actor, CompletionLog c, OffsetDateTime now) {
        var start = c.shutdownStart();
        var end = c.shutdownEnd();
        if (start.isBefore(r.occurrence())
                || !end.isAfter(start)
                || end.isAfter(now)
                || start.getSecond() != 0
                || start.getNano() != 0
                || end.getSecond() != 0
                || end.getNano() != 0) throw bad();
        if (photos(r.id()).stream().noneMatch(f -> f.id().equals(c.photoId())))
            throw missing("本单已关联的完工照片");
        db.update(
                """
        insert into maint.wo_completion_record(created_at,created_by,updated_at,updated_by,wo_id,wo_version,
        round_id,equipment_id,photo_id,shutdown_start,shutdown_end) values(?,?,?,?,?,?,?,?,?,?,?)
        """,
                now,
                actor,
                now,
                actor,
                r.id(),
                r.version() + 1,
                round(r.id(), r.version()),
                r.device(),
                c.photoId(),
                start,
                end);
    }

    Optional<CompletionOriginal> current(UUID order, UUID equipment, UUID actor, int version) {
        return db
                .query(
                        """
        select c.id,c.photo_id,c.shutdown_start,c.shutdown_end,c.created_at
        from maint.wo_completion_record c join maint.wo_action a
          on a.wo_id=c.wo_id and a.version=c.wo_version and a.actor=c.created_by and a.action='record-completion'
        where c.wo_id=? and c.equipment_id=? and c.created_by=? and c.round_id=? and c.wo_version<=?
        order by c.wo_version desc limit 1
        """,
                        (rs, n) -> {
                            var begin = rs.getObject(3, OffsetDateTime.class);
                            var end = rs.getObject(4, OffsetDateTime.class);
                            return new CompletionOriginal(
                                    rs.getObject(1, UUID.class),
                                    rs.getObject(2, UUID.class),
                                    begin,
                                    end,
                                    Duration.between(begin, end).toMinutes(),
                                    rs.getObject(5, OffsetDateTime.class));
                        },
                        order,
                        equipment,
                        actor,
                        round(order, version),
                        version)
                .stream()
                .findFirst();
    }

    CompletionLogView history(State r) {
        if (!Set.of("PENDING_ACCEPTANCE", "CLOSED", "IN_PROGRESS", "SUSPENDED")
                .contains(r.status())) return null;
        var linked =
                db.queryForList(
                        """
                select distinct c.photo_id from maint.wo_completion_record c join maint.wo_execution x
                  on x.wo_id=c.wo_id and x.action='complete' and x.proof->'sources'->'PHOTO'->>'id'=c.id::text
                    and x.proof->>'photo'=c.photo_id::text and c.wo_version<x.version
                where c.wo_id=? and c.equipment_id=? and x.version<=?
                """,
                        UUID.class,
                        r.id(),
                        r.device(),
                        r.version());
        if (linked.isEmpty()) return null;
        var choices = photos(r.id()).stream().filter(p -> linked.contains(p.id())).toList();
        var item =
                current(r.id(), r.device(), r.worker(), r.version())
                        .filter(c -> choices.stream().anyMatch(p -> p.id().equals(c.photoId())))
                        .orElse(null);
        return new CompletionLogView(choices, item);
    }

    CompletionLogView view(State r) {
        var choices = photos(r.id());
        var item =
                current(r.id(), r.device(), r.worker(), r.version())
                        .filter(c -> choices.stream().anyMatch(p -> p.id().equals(c.photoId())))
                        .orElse(null);
        return new CompletionLogView(choices, item);
    }
}

/** Q-656 不接受客户端自报的时长或通过标志，资产提交前仍按原命令核实。 */
@Component
class CompletionRecordSource implements WorkFactSource {
    private final JdbcTemplate db;
    private final CompletionRecords records;
    private final DataScopeChecker scope;
    private final PermissionApi permissions;

    CompletionRecordSource(
            JdbcTemplate db,
            CompletionRecords records,
            DataScopeChecker scope,
            PermissionApi permissions) {
        this.db = db;
        this.records = records;
        this.scope = scope;
        this.permissions = permissions;
    }

    public Set<Kind> supports() {
        return Set.of(Kind.PHOTO, Kind.DOWNTIME);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<Fact> read(Kind kind, Check check) {
        if (!supports().contains(kind) || !bound(check)) return Optional.empty();
        return records.current(check.order(), check.equipment(), check.actor(), check.version())
                .map(
                        c ->
                                new Fact(
                                        kind,
                                        check,
                                        new Reference(
                                                c.id(), c.recordedAt().toInstant(), Instant.MAX),
                                        kind == Kind.PHOTO
                                                ? new Photo(c.photoId())
                                                : new Downtime(c.minutes())));
    }

    public boolean bound(Check check) {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (!"complete".equals(check.action())
                || auth == null
                || !auth.isAuthenticated()
                || !(auth.getPrincipal() instanceof UserPrincipal u)
                || !u.userId().equals(check.actor())
                || !permissions.has(u.userId(), "maint:wo:execute")
                || !permissions.has(u.userId(), "maint:wo:view")
                || !scope.canRead("EQUIPMENT", check.equipment())) return false;
        scope.requireWrite("WO", check.order());
        if (check.command() != null && check.command().path("version").asInt(-1) != check.version())
            return false;
        var locations =
                db.queryForList(
                        """
          select w.location_id from maint.work_order w where w.id=? and w.equipment_id=? and w.executor_id=?
           and w.pinned->>'MAINT_ACCEPT'=? and ((w.status='IN_PROGRESS' and w.version=?) or
            (w.status='PENDING_ACCEPTANCE' and w.version=?+1 and exists(
             select 1 from maint.wo_execution x where x.wo_id=w.id and x.version=w.version
              and x.actor=w.executor_id and x.action='complete' and x.command=?::jsonb)))
           for share of w
          """,
                        UUID.class,
                        check.order(),
                        check.equipment(),
                        check.actor(),
                        check.acceptanceRule().toString(),
                        check.version(),
                        check.version(),
                        check.command() == null ? null : check.command().toString());
        if (locations.size() != 1 || !scope.canRead("ASSET_LOCATION", locations.getFirst()))
            return false;
        return true;
    }
}
