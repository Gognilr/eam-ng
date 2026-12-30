package com.plant.eam.inspection.app;

import static com.plant.eam.inspection.api.AnomalyModel.*;
import static com.plant.eam.inspection.api.InspectionModel.*;
import static com.plant.eam.inspection.app.AnomalyStore.*;
import static com.plant.eam.inspection.app.InspectionAccess.*;

import com.plant.eam.common.PageResult;
import com.plant.eam.common.security.*;
import com.plant.eam.inspection.domain.AnomalyRules;
import java.time.OffsetDateTime;
import java.util.*;
import org.springframework.jdbc.core.namedparam.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@NoDataScope(reason = "范围预选后逐单核原属地及当前引用。分页、计数、发现照片、关联单据和终端摘要均按当前权限返回")
public class AnomalyQueryService {
    private static final int MAX_PAGE_SIZE = 500;

    private final InspectionAccess access;
    private final AnomalyStore store;
    private final AnomalyRepair repair;
    private final AnomalyAccess visibility;
    private final InspectionTasks tasks;
    private final com.plant.eam.asset.api.LocationApi locations;
    private final NamedParameterJdbcTemplate query;

    AnomalyQueryService(
            InspectionAccess access,
            AnomalyStore store,
            AnomalyAccess visibility,
            InspectionTasks tasks,
            com.plant.eam.asset.api.LocationApi locations,
            AnomalyRepair repair) {
        this.repair = repair;
        this.locations = locations;
        this.access = access;
        this.store = store;
        this.visibility = visibility;
        this.tasks = tasks;
        this.query = new NamedParameterJdbcTemplate(store.db);
    }

    private boolean permission(String code) {
        return access.permissions.has(access.actor().userId(), code);
    }

    private List<String> actions(State s) {
        var allowed =
                permission(HANDLE) && visibility.allowed(s, true)
                        ? AnomalyRules.actions(s.status(), s.dual(), s.requested())
                        : List.<String>of();
        if (access.actor().deviceId() == null) {
            var result = new ArrayList<>(allowed);
            result.remove("to-repair");
            if (permission(HANDLE) && repair.offer(s)) result.add("to-repair");
            if (allowed.contains("to-repair")
                    && permission("hazard:hazard:report")
                    && (permission(FieldAccess.RECORD)
                            || !Boolean.TRUE.equals(
                                    store.db.queryForObject(
                                            """
                        select exists(select 1 from inspection.anomaly_occurrence
                        where anomaly_id=? and id=? and record_id is not null)
                        """,
                                            Boolean.class,
                                            s.id(),
                                            s.occurrence())))) result.add("to-hazard");
            return List.copyOf(result);
        }
        return allowed.stream().filter(AnomalySync.FIELD_ACTIONS::contains).toList();
    }

    private boolean due(State s, OffsetDateTime now) {
        return "OBSERVING".equals(s.status()) && s.until() != null && !s.until().isAfter(now);
    }

    private AnomalySummary summary(State s, boolean originals, OffsetDateTime now) {
        var t = s.target();
        String label = null;
        if (t.equipment() != null && permission("asset:equipment:view")) {
            var e = access.equipment.get(t.equipment());
            label = e.equipCode() + " · " + e.name();
        } else if (t.location() != null && permission("asset:location:view")) {
            var loc = locations.get(t.location());
            label = loc.code() + " · " + loc.name();
        }
        return new AnomalySummary(
                s.id(),
                s.no(),
                s.version(),
                s.status(),
                s.level(),
                s.source(),
                t.owner(),
                t.unit(),
                t.equipment(),
                t.location(),
                label,
                s.item(),
                s.name(),
                s.point(),
                s.phenomenon(),
                s.description(),
                s.count(),
                s.first(),
                s.last(),
                s.received(),
                originals ? s.value() : null,
                originals ? s.photos() : List.of(),
                s.deadline(),
                s.escalated(),
                s.until(),
                due(s, now),
                s.dual(),
                actions(s));
    }

    @Transactional(readOnly = true)
    public PageResult<AnomalySummary> list(
            UUID ownerOrgId,
            UUID unitId,
            UUID equipmentId,
            UUID checkItemId,
            String pointCode,
            String status,
            Severity level,
            OffsetDateTime from,
            OffsetDateTime to,
            String keyword,
            int page,
            int size) {
        var actor = access.require(VIEW);
        if (page < 1
                || size < 1
                || size > MAX_PAGE_SIZE
                || from != null && to != null && !from.isBefore(to)) throw bad();
        var scope = access.scope(DOC, false);
        var p =
                new MapSqlParameterSource()
                        .addValue("allOrgs", scope.allOrganizations())
                        .addValue("orgs", PlanStore.organizations(scope))
                        .addValue("participant", scope.participantDocIdsArray())
                        .addValue("owner", ownerOrgId)
                        .addValue("unit", unitId)
                        .addValue("machine", equipmentId)
                        .addValue("item", checkItemId)
                        .addValue("point", pointCode)
                        .addValue("status", status)
                        .addValue("level", Objects.toString(level, null))
                        .addValue("start", from)
                        .addValue("end", to)
                        .addValue("keyword", keyword);
        var keys =
                query.queryForList(
                        """
                select a.id from inspection.anomaly a
                where (:allOrgs or a.owner_org_id=any(cast(:orgs as uuid[])) or a.id=any(cast(:participant as uuid[])))
                  and (cast(:owner as uuid) is null or a.owner_org_id=:owner)
                  and (cast(:unit as uuid) is null or a.unit_id=:unit)
                  and (cast(:machine as uuid) is null or a.equipment_id=:machine)
                  and (cast(:item as uuid) is null or a.check_item_id=:item)
                  and (cast(:point as text) is null or a.point_code=:point)
                  and (cast(:status as text) is null or a.status=:status)
                  and (cast(:level as text) is null or a.level=:level)
                  and (cast(:keyword as text) is null or strpos(lower(concat_ws(' ',a.doc_no,a.item_name,
                          a.phenomenon_code,a.description)),lower(:keyword))>0)
                  and exists(select 1 from inspection.anomaly_occurrence o where o.anomaly_id=a.id
                    and (cast(:start as timestamptz) is null or o.found_at>=:start)
                    and (cast(:end as timestamptz) is null or o.found_at<:end))
                order by a.last_found_at desc,a.id desc
                """,
                        p,
                        UUID.class);
        var result = new ArrayList<AnomalySummary>();
        boolean originals = permission(FieldAccess.RECORD);
        var now = access.now();
        long total = 0;
        for (var key : keys) {
            var s = store.get(key, false);
            if (!visibility.allowed(s, false)) continue;
            if (total++ >= (long) (page - 1) * size && result.size() < size)
                result.add(summary(s, originals, now));
        }
        for (var item : result) visibility.require(store.get(item.id(), false), false);
        if (access.require(VIEW) != actor
                || originals != permission(FieldAccess.RECORD)
                || !scope.grants().equals(access.scope(DOC, false).grants())) throw denied();
        return new PageResult<>(result, total, page, size);
    }

    private TrendEvidence trend(String value) {
        if (value == null) return null;
        var evidence = store.json.readValue(value, TrendEvidence.class);
        var keys = evidence.recordIds();
        var origins =
                store.db.queryForList(
                        """
                select task_id from inspection.record_key where id=any(cast(? as uuid[]))
                """,
                        UUID.class,
                        (Object) keys.toArray(UUID[]::new));
        return origins.size() == keys.size() && origins.stream().allMatch(tasks::visible)
                ? evidence
                : null;
    }

    private List<AnomalyOccurrence> occurrences(UUID key, boolean originals) {
        return store.db.query(
                """
                select * from inspection.anomaly_occurrence where anomaly_id=? order by found_at,received_at,id
                """,
                (r, n) -> {
                    boolean visible = originals || r.getObject("record_id") == null;
                    var policy = store.json.readValue(r.getString("policy"), AnomalyPolicy.class);
                    var images = photos(r, "photo_ids");
                    return new AnomalyOccurrence(
                            id(r, "id"),
                            visible ? id(r, "record_id") : null,
                            visible ? id(r, "task_id") : null,
                            visible ? id(r, "op_id") : null,
                            r.getString("channel"),
                            r.getString("source"),
                            time(r, "found_at"),
                            time(r, "received_at"),
                            r.getBoolean("time_suspect"),
                            Severity.valueOf(r.getString("level")),
                            visible && r.getString("original_level") != null
                                    ? ResultLevel.valueOf(r.getString("original_level"))
                                    : null,
                            visible ? r.getString("value") : null,
                            r.getString("unit_code"),
                            r.getObject("item_version", Integer.class),
                            r.getString("phenomenon_code"),
                            r.getString("description"),
                            visible ? images : List.of(),
                            policy.requirePhoto() && images.isEmpty(),
                            id(r, "person_id"),
                            policy,
                            visible ? trend(r.getString("trend")) : null);
                },
                key);
    }

    private List<AnomalyAction> actions(UUID key) {
        return store.db.query(
                """
                select * from inspection.anomaly_action where anomaly_id=? order by version
                """,
                (r, n) ->
                        new AnomalyAction(
                                r.getInt("version"),
                                r.getString("action"),
                                r.getString("from_status"),
                                r.getString("to_status"),
                                id(r, "person_id"),
                                time(r, "acted_at"),
                                time(r, "received_at"),
                                r.getBoolean("time_suspect"),
                                r.getString("comment"),
                                time(r, "observe_until"),
                                photos(r, "photo_ids"),
                                id(r, "occurrence_id")),
                key);
    }

    private boolean linked(AnomalyBranch branch) {
        return branch.targetId() == null
                || (permission(
                                "WO".equals(branch.targetType())
                                        ? "maint:wo:view"
                                        : "hazard:hazard:view")
                        && access.checker.canRead(branch.targetType(), branch.targetId()));
    }

    @Transactional(readOnly = true)
    public AnomalyDetail detail(UUID key) {
        var user = access.require(VIEW);
        var s = store.get(key, false);
        visibility.require(s, false);
        boolean originals = permission(FieldAccess.RECORD);
        var summary = summary(s, originals, access.now());
        var occurrences = occurrences(key, originals);
        var history = actions(key);
        var branches =
                store.branches(key).stream()
                        .filter(this::linked)
                        .map(repair::project)
                        .flatMap(Optional::stream)
                        .toList();
        visibility.require(s, false);
        if (store.get(key, false).version() != s.version()) throw changed();
        if (access.require(VIEW) != user
                || originals != permission(FieldAccess.RECORD)
                || !branches.stream().allMatch(this::linked)) throw denied();
        return new AnomalyDetail(
                summary, occurrences, history, branches, summary.availableActions());
    }

    record Open(
            UUID id,
            int version,
            UUID equipmentId,
            UUID checkItemId,
            String pointCode,
            String status,
            Severity level,
            int occurrenceCount,
            OffsetDateTime observeUntil,
            boolean recheck,
            boolean recheckDue,
            List<String> availableActions) {}

    List<Open> window(ExecutionStore.Task task, OffsetDateTime now, Set<UUID> marked) {
        if (!permission(VIEW)) return List.of();
        var ids =
                task.snapshot().target().stops().stream()
                        .flatMap(s -> s.equipment().stream())
                        .map(e -> e.machine().equipmentId())
                        .distinct()
                        .toArray(UUID[]::new);
        var keys =
                store.db.queryForList(
                        """
                select id from inspection.anomaly where equipment_id=any(cast(? as uuid[]))
                  and status in ('PENDING','HANDLING','OBSERVING') order by id
                """,
                        UUID.class,
                        (Object) ids);
        var list = new ArrayList<Open>();
        for (var key : keys) {
            var s = store.get(key, false);
            if (!visibility.allowed(s, false)
                    || !Set.of("PENDING", "HANDLING", "OBSERVING").contains(s.status())) continue;
            // B03 §3.6。窗口按起点、编号排序，只有截止前下一次尚未交点的任务标复查。
            boolean recheck =
                    "OBSERVING".equals(s.status())
                            && !task.start().isBefore(s.observed())
                            && task.start().isBefore(s.until())
                            && !task.end().isBefore(now)
                            && task.snapshot().target().stops().stream()
                                    .anyMatch(
                                            stop ->
                                                    !task.submitted().contains(stop.seq())
                                                            && stop.equipment().stream()
                                                                    .anyMatch(
                                                                            m ->
                                                                                    m.machine()
                                                                                            .equipmentId()
                                                                                            .equals(
                                                                                                    s.target()
                                                                                                            .equipment())))
                            && (s.item() == null
                                    || task.items(s.target().equipment()).stream()
                                            .anyMatch(
                                                    c ->
                                                            c.id().equals(s.item())
                                                                    && (s.point() == null
                                                                            ? c.item()
                                                                                    .points()
                                                                                    .isEmpty()
                                                                            : c
                                                                                    .item()
                                                                                    .points()
                                                                                    .stream()
                                                                                    .anyMatch(
                                                                                            p ->
                                                                                                    p.code()
                                                                                                            .equals(
                                                                                                                    s
                                                                                                                            .point())))))
                            && marked.add(key);
            list.add(
                    new Open(
                            key,
                            s.version(),
                            s.target().equipment(),
                            s.item(),
                            s.point(),
                            s.status(),
                            s.level(),
                            s.count(),
                            s.until(),
                            recheck,
                            due(s, now),
                            actions(s).stream()
                                    .filter(AnomalySync.FIELD_ACTIONS::contains)
                                    .toList()));
        }
        return List.copyOf(list);
    }
}
