package com.plant.eam.inspection.app;

import static com.plant.eam.inspection.api.ExecutionModel.*;
import static com.plant.eam.inspection.api.InspectionModel.*;
import static com.plant.eam.inspection.app.FieldAccess.*;
import static com.plant.eam.inspection.app.InspectionAccess.*;
import static com.plant.eam.inspection.app.PlanReferences.*;

import com.plant.eam.common.PageResult;
import com.plant.eam.common.security.*;
import com.plant.eam.inspection.api.InspectionQueryApi;
import com.plant.eam.inspection.domain.ExecutionRules.Photo;
import java.sql.*;
import java.time.OffsetDateTime;
import java.util.*;
import org.springframework.jdbc.core.namedparam.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(readOnly = true)
@NoDataScope(reason = "预选 INSP_TASK 原属地，核原成员、实时设备与位置范围后才统计、分页或返回照片键。响应前按同一主体重核")
public class InspectionRecords implements InspectionQueryApi {
    private static final int MAX_PAGE_SIZE = 500;

    private final InspectionAccess access;
    private final ExecutionStore store;
    private final InspectionTasks tasks;
    private final NamedParameterJdbcTemplate query;

    InspectionRecords(InspectionAccess access, ExecutionStore store, InspectionTasks tasks) {
        this.access = access;
        this.store = store;
        this.tasks = tasks;
        this.query = new NamedParameterJdbcTemplate(store.db);
    }

    private static void page(int page, int size) {
        if (page < 1 || size < 1 || size > MAX_PAGE_SIZE) throw bad();
    }

    private static void range(OffsetDateTime from, OffsetDateTime to) {
        if (from == null || to == null || !from.isBefore(to)) throw bad();
    }

    private void require(UUID id) {
        if (!tasks.visible(id)) throw missing();
    }

    private record Selection(
            UserPrincipal actor, String permission, List<UUID> representatives, String ids) {}

    private Selection select(String permission, UUID task, List<UUID> candidates) {
        var user = access.require(permission);
        if (task != null) require(task);
        var scope = access.scope(TASK, false);
        var groups =
                store.db.query(
                        """
                select array_agg(id order by id) from inspection.task where (not risk_check or risk_measure_id is not null) and (? or target_kind<>'SWITCH')
                and (? or owner_org_id=any(cast(? as uuid[]))) and id=any(cast(? as uuid[]))
                group by plan_id,plan_version
                """,
                        (r, n) -> (UUID[]) r.getArray(1).getArray(),
                        VIEW.equals(permission),
                        scope.allOrganizations(),
                        PlanStore.organizations(scope),
                        candidates.toArray(UUID[]::new));
        var ids = new StringJoiner(",", "{", "}");
        var representatives = new ArrayList<UUID>();
        for (var group : groups) {
            // 61 同一计划版本冻结同一成员、实物、原归属及范围维度。执行变化不改归属。
            if (!tasks.visible(group[0])) continue;
            representatives.add(group[0]);
            for (var id : group) ids.add(id.toString());
        }
        return new Selection(user, permission, List.copyOf(representatives), ids.toString());
    }

    private void recheck(Selection selection) {
        for (var id : selection.representatives()) require(id);
        if (access.require(selection.permission()) != selection.actor()) throw denied();
    }

    public ExecutionHistory history(UUID id) {
        var actor = access.require(VIEW);
        access.require(RECORD);
        require(id);
        var task = store.load(id, false);
        var actions =
                store.db.query(
                        """
                select op_id,action,seq,task_point_id,person_id,device_id,device_time,received_at,
                    time_suspect,timing,reason,photos from inspection.execution where task_id=?
                order by received_at,op_id
                """,
                        (r, n) ->
                                new InspectionAction(
                                        r.getObject(1, UUID.class),
                                        r.getString(2),
                                        r.getInt(3),
                                        r.getObject(4, UUID.class),
                                        r.getObject(5, UUID.class),
                                        r.getObject(6, UUID.class),
                                        r.getObject(7, OffsetDateTime.class),
                                        r.getObject(8, OffsetDateTime.class),
                                        r.getBoolean(9),
                                        r.getString(10),
                                        r.getString(11),
                                        Arrays.stream(
                                                        store.json.readValue(
                                                                r.getString(12), Photo[].class))
                                                .map(Photo::fileId)
                                                .toList()),
                        id);
        var machines =
                store.db.query(
                        """
                select m.op_id,m.equipment_id,m.before_state,m.equip_state,m.equipment_version,m.run_event,m.expected
                from inspection.submission_machine m join inspection.execution e on m.op_id=e.op_id
                where e.task_id=? order by e.seq,m.equipment_id
                """,
                        (r, n) ->
                                new MachineConfirmation(
                                        r.getObject(1, UUID.class),
                                        r.getObject(2, UUID.class),
                                        r.getString(3),
                                        r.getString(4),
                                        r.getInt(5),
                                        r.getString(6),
                                        r.getInt(7)),
                        id);
        var results =
                store.db.query(
                        """
                select id,kind,assessed_at,completed_at,timing,time_suspect,missed_points,missed_items,
                    nfc_abnormal_count,item_total,item_done,penalty_enabled from inspection.assessment
                where task_id=? order by assessed_at,kind='MISSED' desc
                """,
                        (r, n) ->
                                new InspectionAssessment(
                                        r.getObject(1, UUID.class),
                                        r.getString(2),
                                        r.getObject(3, OffsetDateTime.class),
                                        r.getObject(4, OffsetDateTime.class),
                                        r.getString(5),
                                        r.getBoolean(6),
                                        List.of((Integer[]) r.getArray(7).getArray()),
                                        List.of(
                                                store.json.readValue(
                                                        r.getString(8), MissingItem[].class)),
                                        r.getInt(9),
                                        r.getInt(10),
                                        r.getInt(11),
                                        r.getBoolean(12)),
                        id);
        require(id);
        if (access.require(VIEW) != actor || access.require(RECORD) != actor) throw denied();
        if (!Objects.equals(
                task.version(),
                store.db.queryForObject(
                        "select version from inspection.task where id=?", Integer.class, id)))
            throw changed();
        return new ExecutionHistory(
                id,
                task.version(),
                actions,
                machines,
                results,
                task.suspect(),
                (int)
                        actions.stream()
                                .filter(a -> ExecutionInput.DAMAGE.equals(a.action()))
                                .count(),
                List.of());
    }

    static InspectionReading mapReading(ResultSet r, int index) throws SQLException {
        return new InspectionReading(
                r.getObject("id", UUID.class),
                r.getObject("record_at", OffsetDateTime.class),
                r.getObject("received_at", OffsetDateTime.class),
                r.getObject("task_id", UUID.class),
                r.getObject("task_point_id", UUID.class),
                r.getInt("seq"),
                r.getObject("equipment_id", UUID.class),
                r.getObject("check_item_id", UUID.class),
                r.getString("item_code"),
                CheckType.valueOf(r.getString("item_type")),
                r.getString("point_code"),
                Layer.valueOf(r.getString("layer")),
                r.getString("equip_state"),
                r.getBigDecimal("value_num"),
                r.getObject("value_int", Integer.class),
                r.getString("value_text"),
                r.getString("observe_result"),
                r.getString("phenomenon_code"),
                ResultLevel.valueOf(r.getString("level")),
                r.getString("leak_kind"),
                List.of((UUID[]) r.getArray("photo_ids").getArray()),
                r.getObject("person_id", UUID.class),
                r.getObject("device_id", UUID.class),
                r.getObject("op_id", UUID.class),
                r.getObject("owner_org_id", UUID.class),
                r.getObject("unit_id", UUID.class),
                r.getBoolean("time_suspect"),
                r.getBoolean("same_value_flag"),
                r.getString("source"),
                r.getObject("item_version", Integer.class),
                r.getString("unit_code"));
    }

    public InspectionReading reading(UUID id) {
        var actor = access.require(RECORD);
        var task =
                store
                        .db
                        .queryForList(
                                "select task_id from inspection.record_key where id=?",
                                UUID.class,
                                id)
                        .stream()
                        .findFirst()
                        .orElseThrow(InspectionAccess::missing);
        require(task);
        var row =
                store
                        .db
                        .query(
                                """
                select r.* from inspection.record_key k join inspection.record r
                  on r.id=k.id and r.record_at=k.record_at and r.task_id=k.task_id
                where k.id=? and k.task_id=?
                """,
                                InspectionRecords::mapReading,
                                id,
                                task)
                        .stream()
                        .findFirst()
                        .orElseThrow(InspectionAccess::missing);
        require(task);
        if (access.require(RECORD) != actor) throw denied();
        return row;
    }

    public PageResult<InspectionReading> records(
            UUID task,
            UUID equipment,
            UUID item,
            String code,
            String point,
            OffsetDateTime from,
            OffsetDateTime to,
            int page,
            int size) {
        page(page, size);
        var actor = access.require(RECORD);
        if (task == null || from != null || to != null) range(from, to);
        if (task != null) require(task);
        if (equipment != null) access.checker.requireRead(EQUIP, equipment);
        var p =
                new MapSqlParameterSource("task", task)
                        .addValue("equip", equipment)
                        .addValue("item", item)
                        .addValue("code", code)
                        .addValue("point", point)
                        .addValue("start", from)
                        .addValue("end", to)
                        .addValue("limit", size)
                        .addValue("offset", (page - 1L) * size);
        var candidates =
                query.queryForList(
                        """
                select distinct task_id from inspection.record where task_id is not null
                and (cast(:task as uuid) is null or task_id=:task)
                and (cast(:equip as uuid) is null or equipment_id=:equip)
                and (cast(:item as uuid) is null or check_item_id=:item)
                and (cast(:code as varchar) is null or item_code=:code)
                and (cast(:point as varchar) is null or point_code=:point)
                and (cast(:start as timestamptz) is null or record_at>=:start)
                and (cast(:end as timestamptz) is null or record_at<:end)
                """,
                        p,
                        UUID.class);
        var allowed = select(RECORD, task, candidates);
        p.addValue("ids", allowed.ids());
        long total =
                query.queryForObject(
                        """
                select count(*) from inspection.record where task_id=any(cast(:ids as uuid[]))
                and (cast(:equip as uuid) is null or equipment_id=:equip)
                and (cast(:item as uuid) is null or check_item_id=:item)
                and (cast(:code as varchar) is null or item_code=:code)
                and (cast(:point as varchar) is null or point_code=:point)
                and (cast(:start as timestamptz) is null or record_at>=:start)
                and (cast(:end as timestamptz) is null or record_at<:end)
                """,
                        p,
                        Long.class);
        var rows =
                query.query(
                        """
                select * from inspection.record where task_id=any(cast(:ids as uuid[]))
                and (cast(:equip as uuid) is null or equipment_id=:equip)
                and (cast(:item as uuid) is null or check_item_id=:item)
                and (cast(:code as varchar) is null or item_code=:code)
                and (cast(:point as varchar) is null or point_code=:point)
                and (cast(:start as timestamptz) is null or record_at>=:start)
                and (cast(:end as timestamptz) is null or record_at<:end)
                order by record_at desc,id desc limit :limit offset :offset
                """,
                        p,
                        InspectionRecords::mapReading);
        for (var id : rows.stream().map(InspectionReading::taskId).distinct().toList()) require(id);
        recheck(allowed);
        if (actor != allowed.actor()) throw denied();
        return new PageResult<>(rows, total, page, size);
    }

    @Override
    public List<MeasureSeriesPoint> series(
            UUID equipmentId,
            String itemCode,
            String pointCode,
            OffsetDateTime from,
            OffsetDateTime to) {
        var actor = access.require(RECORD);
        range(from, to);
        if (equipmentId == null || itemCode == null || itemCode.isBlank()) throw bad();
        access.checker.requireRead(EQUIP, equipmentId);
        var candidates =
                store.db.queryForList(
                        """
                select distinct task_id from inspection.record where equipment_id=? and item_code=?
                and point_code is not distinct from cast(? as varchar) and item_type='MEASURE'
                and record_at>=? and record_at<? and task_id is not null
                """,
                        UUID.class,
                        equipmentId,
                        itemCode,
                        pointCode,
                        from,
                        to);
        var allowed = select(RECORD, null, candidates);
        var result =
                store.db.query(
                        """
                select id,record_at,task_id,check_item_id,point_code,value_num,level,time_suspect,same_value_flag,item_version,unit_code,received_at
                from inspection.record where equipment_id=? and item_code=?
                and point_code is not distinct from cast(? as varchar) and item_type='MEASURE'
                and record_at>=? and record_at<? and task_id=any(cast(? as uuid[])) order by record_at,id
                """,
                        (r, n) ->
                                new MeasureSeriesPoint(
                                        r.getObject(1, UUID.class),
                                        r.getObject(2, OffsetDateTime.class),
                                        r.getObject(3, UUID.class),
                                        r.getObject(4, UUID.class),
                                        r.getString(5),
                                        r.getBigDecimal(6),
                                        ResultLevel.valueOf(r.getString(7)),
                                        r.getBoolean(8),
                                        r.getBoolean(9),
                                        r.getObject(10, Integer.class),
                                        r.getString(11),
                                        r.getObject(12, OffsetDateTime.class)),
                        equipmentId,
                        itemCode,
                        pointCode,
                        from,
                        to,
                        allowed.ids());
        access.checker.requireRead(EQUIP, equipmentId);
        recheck(allowed);
        if (actor != allowed.actor()) throw denied();
        return result;
    }

    public InspectionStatistics statistics(
            OffsetDateTime from,
            OffsetDateTime to,
            UUID team,
            UUID post,
            UUID route,
            UUID person,
            UUID plan,
            UUID unit,
            String status) {
        var actor = access.require(VIEW);
        range(from, to);
        var candidates =
                store.db.queryForList(
                        """
                select id from inspection.task where (not risk_check or risk_measure_id is not null) and status<>'CANCELLED'
                and window_start>=? and window_start<? and (cast(? as uuid) is null or exec_org_id=?)
                and (cast(? as uuid) is null or exec_post_id=?) and (cast(? as uuid) is null or route_id=?)
                and (cast(? as uuid) is null or executor_id=?) and (cast(? as uuid) is null or plan_id=?)
                and (cast(? as uuid) is null or unit_id=?) and (cast(? as varchar) is null or status=?)
                """,
                        UUID.class,
                        from,
                        to,
                        team,
                        team,
                        post,
                        post,
                        route,
                        route,
                        person,
                        person,
                        plan,
                        plan,
                        unit,
                        unit,
                        status,
                        status);
        var selection = select(VIEW, null, candidates);
        var result =
                store.db.queryForObject(
                        """
                select count(*),count(t.completed_at),count(*) filter(where t.status='COMPLETED'),
                    count(*) filter(where t.status='COMPLETED_LATE'),count(m.id),
                    coalesce(sum(cardinality(coalesce(m.missed_points,f.missed_points))),0),
                    coalesce(sum(jsonb_array_length(coalesce(m.missed_items,f.missed_items))),0),
                    coalesce(sum(t.nfc_abnormal_count),0),count(*) filter(where t.time_suspect),
                    count(*) filter(where coalesce(f.timing,sw.timing)='DELAYED_UPLOAD')
                from inspection.task t left join inspection.assessment m on m.task_id=t.id and m.kind='MISSED'
                left join inspection.assessment f on f.task_id=t.id and f.kind<>'MISSED'
                left join inspection.switch_record sw on sw.task_id=t.id
                where t.id=any(cast(? as uuid[])) and t.status<>'CANCELLED'
                """,
                        (r, n) ->
                                new InspectionStatistics(
                                        r.getLong(1),
                                        r.getLong(2),
                                        r.getLong(3),
                                        r.getLong(4),
                                        r.getLong(5),
                                        r.getLong(6),
                                        r.getLong(7),
                                        r.getLong(8),
                                        r.getLong(9),
                                        r.getLong(10)),
                        selection.ids());
        recheck(selection);
        if (actor != selection.actor()) throw denied();
        return result;
    }

    public PageResult<InspectionPenalty> penalties(UUID task, String period, int page, int size) {
        var actor = access.require(PENALTY);
        page(page, size);
        if (task == null && period == null) throw bad();
        var candidates =
                store.db.queryForList(
                        """
                select distinct task_id from inspection.penalty where (cast(? as uuid) is null or task_id=?)
                and (cast(? as varchar) is null or period=?)
                """,
                        UUID.class,
                        task,
                        task,
                        period,
                        period);
        var selection = select(PENALTY, task, candidates);
        long count =
                store.db.queryForObject(
                        """
                select count(*) from inspection.penalty where task_id=any(cast(? as uuid[]))
                and (cast(? as varchar) is null or period=?)
                """,
                        Long.class,
                        selection.ids(),
                        period,
                        period);
        var result =
                store.db.query(
                        """
                select id,task_id,assessment_id,missed_kind,missed_key,target_kind,team_org_id,person_id,
                    points,period,rule_version_id,voided,void_reason from inspection.penalty
                where task_id=any(cast(? as uuid[])) and (cast(? as varchar) is null or period=?)
                order by created_at desc,id desc limit ? offset ?
                """,
                        (r, n) ->
                                new InspectionPenalty(
                                        r.getObject(1, UUID.class),
                                        r.getObject(2, UUID.class),
                                        r.getObject(3, UUID.class),
                                        r.getString(4),
                                        r.getString(5),
                                        r.getString(6),
                                        r.getObject(7, UUID.class),
                                        r.getObject(8, UUID.class),
                                        r.getBigDecimal(9),
                                        r.getString(10),
                                        r.getObject(11, UUID.class),
                                        r.getBoolean(12),
                                        r.getString(13)),
                        selection.ids(),
                        period,
                        period,
                        size,
                        (page - 1L) * size);
        recheck(selection);
        if (actor != selection.actor()) throw denied();
        return new PageResult<>(result, count, page, size);
    }
}
