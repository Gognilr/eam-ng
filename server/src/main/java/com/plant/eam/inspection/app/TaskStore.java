package com.plant.eam.inspection.app;

import static com.plant.eam.inspection.api.PlanModel.*;
import static com.plant.eam.inspection.app.InspectionAccess.*;

import com.plant.eam.common.*;
import com.plant.eam.common.security.NoDataScope;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import tools.jackson.databind.ObjectMapper;

import java.time.*;
import java.util.*;

@Component
@NoDataScope(reason = "任务写入以已锁日常计划为界，重排需原任务范围、状态、版本及未开始证明，打卡点只从原版同键生成")
class TaskStore {
    private final JdbcTemplate db;
    private final Ids ids;
    private final ObjectMapper json;

    TaskStore(JdbcTemplate db, Ids ids, ObjectMapper json) {
        this.db = db;
        this.ids = ids;
        this.json = json;
    }

    record Pending(UUID id, int version, OffsetDateTime start, TaskSnapshot snapshot) {}

    int pendingCount(UUID plan, OffsetDateTime now) {
        return db.queryForObject(
                """
                select count(*) from inspection.task t where plan_id=? and (not risk_check or risk_measure_id is not null) and status='PENDING'
                and started_at is null and window_end>? and completed_at is null and executor_id is null
                and point_done=0 and item_done=0 and not exists
                (select 1 from inspection.task_point p where p.task_id=t.id and (p.status<>'PENDING' or p.checkin_at is not null))
                """,
                Integer.class,
                plan,
                now);
    }

    List<Pending> pending(UUID plan, OffsetDateTime now) {
        return db.query(
                """
                select id,version,window_start,snapshot from inspection.task t where plan_id=? and (not risk_check or risk_measure_id is not null)
                and status='PENDING' and started_at is null and window_end>? and completed_at is null
                and executor_id is null and point_done=0 and item_done=0
                and not exists (select 1 from inspection.task_point p where p.task_id=t.id
                    and (p.status<>'PENDING' or p.checkin_at is not null))
                order by window_start,id for update
                """,
                (r, n) ->
                        new Pending(
                                r.getObject(1, UUID.class),
                                r.getInt(2),
                                r.getObject(3, OffsetDateTime.class),
                                json.readValue(r.getString(4), TaskSnapshot.class)),
                plan,
                now);
    }

    void withdraw(UUID plan, Pending task, UUID actor, OffsetDateTime now, String reason) {
        written(
                db.update(
                        """
                        update inspection.task t set status='CANCELLED',withdraw_reason=?,withdrawn_at=?,updated_by=?,
                        updated_at=?,version=version+1 where id=? and plan_id=? and version=? and (not risk_check or risk_measure_id is not null)
                        and status='PENDING' and started_at is null and completed_at is null and window_end>?
                        and executor_id is null and point_done=0 and item_done=0
                        and not exists (select 1 from inspection.task_point p where p.task_id=t.id
                            and (p.status<>'PENDING' or p.checkin_at is not null))
                        """,
                        reason,
                        now,
                        actor,
                        now,
                        task.id(),
                        plan,
                        task.version(),
                        now));
    }

    Set<Instant> existing(UUID plan, OffsetDateTime from, OffsetDateTime until) {
        var rows =
                db.queryForList(
                        """
                        select window_start from inspection.task where plan_id=? and window_start>=? and window_start<?
                        and status<>'CANCELLED'
                        """,
                        OffsetDateTime.class,
                        plan,
                        from,
                        until);
        var result = new HashSet<Instant>();
        rows.forEach(t -> result.add(t.toInstant()));
        return result;
    }

    UUID append(
            PlanStore.Plan plan,
            InspectionCalendar.Window window,
            TaskSnapshot snapshot,
            String payload,
            int total,
            OffsetDateTime now,
            UUID actor) {
        var id = ids.newId();
        var points =
                snapshot.target().stops().stream().filter(s -> s.checkpointId() != null).toList();
        var end = window.start().plusMinutes(plan.definition().windowMinutes());
        int count =
                db.update(
                        """
                        insert into inspection.task(id,created_at,created_by,plan_id,plan_version,plan_name,layer,target_kind,
                            route_id,obj_group_id,position_group_id,owner_org_id,unit_id,exec_org_id,exec_post_id,exec_post_org_id,
                            window_start,window_end,event_id,snapshot,point_total,item_total,risk_check,risk_measure_id,risk_equipment,risk_item,risk_content)
                        select ?,?,?,id,version,name,layer,target_kind,route_id,obj_group_id,position_group_id,owner_org_id,
                            unit_id,exec_org_id,exec_post_id,exec_post_org_id,?,?,?,cast(? as jsonb),?,?,risk_check,risk_measure_id,risk_equipment,risk_item,risk_content
                        from inspection.plan where id=? and version=? and enabled and not paused and not unit_paused and not risk_paused and (not risk_check or risk_measure_id is not null)
                        on conflict (plan_id,window_start) where status<>'CANCELLED' do nothing
                        """,
                        id,
                        now,
                        actor,
                        window.start(),
                        end,
                        window.event(),
                        payload,
                        points.size(),
                        total,
                        plan.id(),
                        plan.version());
        if (count == 0) {
            if (!existing(plan.id(), window.start(), end).contains(window.start().toInstant()))
                throw changed();
            return null;
        }
        for (var point : points) {
            written(
                    db.update(
                            """
                            insert into inspection.task_point(id,created_at,created_by,task_id,seq,checkpoint_id,checkpoint_version,nfc_uid)
                            select ?,?,?,?,?,id,version,nfc_uid from inspection.checkpoint
                            where id=? and version=? and enabled and (not ? or nfc_uid is not null)
                            """,
                            ids.newId(),
                            now,
                            actor,
                            id,
                            point.seq(),
                            point.checkpointId(),
                            point.checkpointVersion(),
                            plan.definition().nfcRequired()));
        }
        return id;
    }
}
