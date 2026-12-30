package com.plant.eam.inspection.app;

import static com.plant.eam.inspection.api.InspectionModel.Layer;
import static com.plant.eam.inspection.api.PlanModel.*;
import static com.plant.eam.inspection.app.InspectionAccess.*;
import static com.plant.eam.inspection.app.PlanReferences.*;
import static com.plant.eam.inspection.domain.InspectionWindows.ZONE;

import com.plant.eam.common.*;
import com.plant.eam.common.security.NoDataScope;
import java.sql.*;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.*;
import org.springframework.jdbc.core.namedparam.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

@Service
@Transactional(readOnly = true)
@NoDataScope(reason = "监控按 INSP_TASK 属地及原计划版本核查作业组、岗位、点位、实物原范围与当前范围后分页；详情按任务编号复核")
public class InspectionTasks {
    private static final int MAX_PAGE_SIZE = 500;

    private final JdbcTemplate db;
    private final NamedParameterJdbcTemplate query;
    private final InspectionAccess access;
    private final PlanReferences refs;
    private final ObjectMapper json;

    InspectionTasks(
            JdbcTemplate db, InspectionAccess access, PlanReferences refs, ObjectMapper json) {
        this.db = db;
        this.query = new NamedParameterJdbcTemplate(db);
        this.access = access;
        this.refs = refs;
        this.json = json;
    }

    static ShiftWindow shift(OffsetDateTime at, List<String> clocks) {
        if (clocks == null || clocks.isEmpty()) return null;
        var date = at.atZoneSameInstant(ZONE).toLocalDate();
        var bounds = new TreeSet<OffsetDateTime>();
        for (int day = -1; day <= 1; day++)
            for (var value : clocks)
                bounds.add(
                        date.plusDays(day)
                                .atTime(LocalTime.parse(value))
                                .atZone(ZONE)
                                .toOffsetDateTime());
        var start = bounds.floor(at.atZoneSameInstant(ZONE).toOffsetDateTime());
        return new ShiftWindow(
                start.toLocalDate() + " " + start.toLocalTime(), start, bounds.higher(start));
    }

    private TaskSummary summary(ResultSet r, int n) throws SQLException {
        return new TaskSummary(
                r.getObject("id", UUID.class),
                r.getInt("version"),
                r.getLong("sync_seq"),
                r.getObject("plan_id", UUID.class),
                r.getInt("plan_version"),
                r.getString("plan_name"),
                Layer.valueOf(r.getString("layer")),
                PlanTarget.valueOf(r.getString("target_kind")),
                r.getObject("target_id", UUID.class),
                r.getObject("owner_org_id", UUID.class),
                r.getObject("unit_id", UUID.class),
                r.getObject("exec_org_id", UUID.class),
                r.getObject("exec_post_id", UUID.class),
                r.getObject("exec_post_org_id", UUID.class),
                r.getObject("window_start", OffsetDateTime.class),
                r.getObject("window_end", OffsetDateTime.class),
                InspectionTaskState.valueOf(r.getString("status")),
                r.getObject("started_at", OffsetDateTime.class),
                r.getObject("completed_at", OffsetDateTime.class),
                r.getObject("executor_id", UUID.class),
                r.getInt("point_total"),
                r.getInt("point_done"),
                r.getInt("item_total"),
                r.getInt("item_done"),
                r.getInt("abnormal_count"),
                r.getBoolean("suspicious"),
                r.getObject("withdrawn_at", OffsetDateTime.class),
                r.getString("withdraw_reason"),
                r.getObject("event_id", UUID.class),
                shift(
                        r.getObject("window_start", OffsetDateTime.class),
                        json.readValue(r.getString("snapshot"), TaskSnapshot.class).shiftStarts()));
    }

    private TaskSnapshot snapshot(UUID id) {
        return db
                .query(
                        """
                        select snapshot from inspection.task where id=? and (not risk_check or risk_measure_id is not null)
                        """,
                        (r, n) -> json.readValue(r.getString(1), TaskSnapshot.class),
                        id)
                .stream()
                .findFirst()
                .orElseThrow(InspectionAccess::missing);
    }

    boolean visible(UUID id) {
        return visibleSnapshot(id).isPresent();
    }

    Optional<TaskSnapshot> visibleSnapshot(UUID id) {
        if (!access.checker.canRead(TASK, id)) return Optional.empty();
        var snap = snapshot(id);
        return refs.visible(snap.definition(), snap.target())
                ? Optional.of(snap)
                : Optional.empty();
    }

    private record Revision(UUID plan, int version) {}

    private record Candidate(Revision revision, UUID id, long matches) {}

    public PageResult<TaskSummary> list(
            UUID plan,
            UUID team,
            UUID post,
            UUID route,
            UUID unit,
            InspectionTaskState status,
            LocalDate from,
            LocalDate to,
            int page,
            int size) {
        if (page < 1
                || size < 1
                || size > MAX_PAGE_SIZE
                || from != null && to != null && from.isAfter(to)) throw bad();
        var actor = access.require(VIEW);
        var scope = access.scope(TASK, false);
        var parameters =
                new MapSqlParameterSource("all", scope.allOrganizations())
                        .addValue("orgs", PlanStore.organizations(scope))
                        .addValue("plan", plan)
                        .addValue("team", team)
                        .addValue("post", post)
                        .addValue("route", route)
                        .addValue("unit", unit)
                        .addValue("state", Objects.toString(status, null))
                        .addValue(
                                "start",
                                from == null ? null : from.atStartOfDay(ZONE).toOffsetDateTime())
                        .addValue(
                                "end",
                                to == null
                                        ? null
                                        : to.plusDays(1).atStartOfDay(ZONE).toOffsetDateTime());
        // 同一计划版本的成员和分派相同。先核该版引用，避免按每一个时间窗重复解包。
        var revisions =
                query.query(
                        """
                        select distinct on (plan_id,plan_version) plan_id,plan_version,id,
                        count(*) over (partition by plan_id,plan_version) as matches
                        from inspection.task
                        where (not risk_check or risk_measure_id is not null) and (:all or owner_org_id=any(cast(:orgs as uuid[])))
                        and (cast(:plan as uuid) is null or plan_id=:plan)
                        and (cast(:team as uuid) is null or exec_org_id=:team)
                        and (cast(:post as uuid) is null or exec_post_id=:post)
                        and (cast(:route as uuid) is null or route_id=:route)
                        and (cast(:unit as uuid) is null or unit_id=:unit)
                        and (cast(:state as varchar) is null or status=:state)
                        and (cast(:start as timestamptz) is null or window_start>=:start)
                        and (cast(:end as timestamptz) is null or window_start<:end)
                        order by plan_id,plan_version,id
                        """,
                        parameters,
                        (r, n) ->
                                new Candidate(
                                        new Revision(r.getObject(1, UUID.class), r.getInt(2)),
                                        r.getObject(3, UUID.class),
                                        r.getLong(4)));
        var allowed = revisions.stream().filter(c -> visible(c.id())).toList();
        long total = allowed.stream().mapToLong(Candidate::matches).sum();
        parameters
                .addValue(
                        "versions",
                        json.writeValueAsString(allowed.stream().map(Candidate::revision).toList()))
                .addValue("limit", size)
                .addValue("offset", ((long) page - 1) * size);
        var rows =
                query.query(
                        """
                        select id,version,sync_seq,plan_id,plan_version,plan_name,layer,target_kind,
                        coalesce(route_id,obj_group_id,position_group_id) as target_id,owner_org_id,unit_id,
                        exec_org_id,exec_post_id,exec_post_org_id,window_start,window_end,status,started_at,completed_at,
                        executor_id,point_total,point_done,item_total,item_done,abnormal_count,suspicious,withdrawn_at,
                        withdraw_reason,event_id,snapshot from inspection.task
                        where (not risk_check or risk_measure_id is not null) and (:all or owner_org_id=any(cast(:orgs as uuid[])))
                        and (plan_id,plan_version) in (
                            select v.plan,v.version from jsonb_to_recordset(cast(:versions as jsonb)) as v(plan uuid,version integer))
                        and (cast(:plan as uuid) is null or plan_id=:plan)
                        and (cast(:team as uuid) is null or exec_org_id=:team)
                        and (cast(:post as uuid) is null or exec_post_id=:post)
                        and (cast(:route as uuid) is null or route_id=:route)
                        and (cast(:unit as uuid) is null or unit_id=:unit)
                        and (cast(:state as varchar) is null or status=:state)
                        and (cast(:start as timestamptz) is null or window_start>=:start)
                        and (cast(:end as timestamptz) is null or window_start<:end)
                        order by window_start desc,id desc limit :limit offset :offset
                        """,
                        parameters,
                        this::summary);
        for (var row : rows) if (!visible(row.id())) throw missing();
        if (actor != access.require(VIEW)
                || !new HashSet<>(scope.grants())
                        .equals(new HashSet<>(access.scope(TASK, false).grants()))) throw denied();
        return new PageResult<>(rows, total, page, size);
    }

    public InspectionTaskView get(UUID id) {
        var actor = access.require(VIEW);
        access.checker.requireRead(TASK, id);
        var task =
                db
                        .query(
                                """
                                select t.*,coalesce(route_id,obj_group_id,position_group_id) as target_id
                                from inspection.task t where id=? and (not risk_check or risk_measure_id is not null)
                                """,
                                this::summary,
                                id)
                        .stream()
                        .findFirst()
                        .orElseThrow(InspectionAccess::missing);
        var snap = snapshot(id);
        if (!refs.visible(snap.definition(), snap.target())) throw missing();
        var points =
                db.query(
                        """
                        select id,version,seq,checkpoint_id,checkpoint_version,status,checkin_at,person_id,too_fast
                        from inspection.task_point where task_id=? order by seq
                        """,
                        (r, n) ->
                                new TaskPointView(
                                        r.getObject(1, UUID.class),
                                        r.getInt(2),
                                        r.getInt(3),
                                        r.getObject(4, UUID.class),
                                        r.getInt(5),
                                        r.getString(6),
                                        r.getObject(7, OffsetDateTime.class),
                                        r.getObject(8, UUID.class),
                                        r.getBoolean(9)),
                        id);
        if (!visible(id) || actor != access.require(VIEW)) throw missing();
        if (!Objects.equals(
                task.version(),
                db.queryForObject(
                        "select version from inspection.task where id=?", Integer.class, id)))
            throw changed();
        // §8.1 监控仅查看，终端执行动作由 §8.2 独立核身份和窗口。
        return new InspectionTaskView(task, snap, points, List.of());
    }
}
