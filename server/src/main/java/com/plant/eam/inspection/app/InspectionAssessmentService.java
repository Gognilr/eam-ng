package com.plant.eam.inspection.app;

import static com.plant.eam.inspection.api.ExecutionModel.*;
import static com.plant.eam.inspection.app.ExecutionStore.*;
import static com.plant.eam.inspection.app.InspectionAccess.*;
import static com.plant.eam.inspection.app.PlanReferences.TASK;

import com.plant.eam.common.Ids;
import com.plant.eam.common.security.NoDataScope;
import com.plant.eam.config.api.FeatureFlagApi;
import com.plant.eam.inspection.domain.ExecutionRules.Timing;
import com.plant.eam.notify.api.*;
import java.time.*;
import java.util.*;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

@Service
@NoDataScope(reason = "仅判定未撤回、已过原窗口的日常巡检。补交与定时器共用任务行锁、首次判定唯一键和通知依据")
public class InspectionAssessmentService {
    private final ExecutionStore store;
    private final InspectionAccess access;
    private final InspectionPenaltyPolicy penalty;
    private final FeatureFlagApi flags;
    private final NotifyApi notify;
    private final ApplicationEventPublisher events;
    private final Ids ids;

    InspectionAssessmentService(
            ExecutionStore store,
            InspectionAccess access,
            InspectionPenaltyPolicy penalty,
            FeatureFlagApi flags,
            NotifyApi notify,
            ApplicationEventPublisher events,
            Ids ids) {
        this.store = store;
        this.access = access;
        this.penalty = penalty;
        this.flags = flags;
        this.notify = notify;
        this.events = events;
        this.ids = ids;
    }

    List<UUID> due() {
        return store.db.queryForList(
                """
                select id from inspection.task where status in ('PENDING','IN_PROGRESS')
                and (not risk_check or risk_measure_id is not null) and target_kind<>'SWITCH' and window_end<? order by window_end,id
                """,
                UUID.class,
                access.now());
    }

    void partitions() {
        store.db.queryForList("select inspection.ensure_record_months()");
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void expire(UUID taskId) {
        var task = store.load(taskId, true);
        var now = access.now();
        if (task.open() && !"MISSED".equals(task.status()) && now.isAfter(task.end()))
            miss(task, now);
    }

    void miss(Task task, OffsetDateTime now) {
        var result = assess(task, null, now);
        written(
                store.db.update(
                        """
                update inspection.task set status='MISSED',version=version+1,updated_at=?,updated_by=null,
                    item_total=? where id=? and status in ('PENDING','IN_PROGRESS')
                """,
                        now,
                        result.itemTotal(),
                        task.id()));
        var event = new TaskMissed(result.id(), task.id(), now);
        notify.publishEvent(
                new NotifyEventCommand(
                        event.assessmentId(),
                        TaskMissed.TYPE,
                        Map.of("ownerOrgId", task.plan().ownerOrgId()),
                        TASK,
                        task.id()));
        events.publishEvent(event);
        access.record(
                "task.missed", TASK, task.id(), null, Map.of("assessmentId", event.assessmentId()));
    }

    void finish(Action action) {
        var task = store.load(action.task().id(), true);
        var result = assess(task, action, action.received());
        written(
                store.db.update(
                        """
                update inspection.task set status=?,completed_at=?,item_total=?,updated_at=?,updated_by=?,
                    version=version+1 where id=? and status in ('IN_PROGRESS','MISSED') and completed_at is null
                """,
                        result.kind(),
                        action.at(),
                        result.itemTotal(),
                        action.received(),
                        action.actor().userId(),
                        task.id()));
    }

    private InspectionAssessment assess(Task task, Action finish, OffsetDateTime now) {
        var missing =
                task.points().values().stream()
                        .filter(p -> !p.visited())
                        .map(Point::seq)
                        .sorted()
                        .toList();
        var omissions = new ArrayList<MissingItem>();
        // 已提交的整点在入库时逐测点核齐。未到达的设备没有现场确认，不以日后状态覆盖原任务。
        for (var stop : task.snapshot().target().stops()) {
            if (task.submitted().contains(stop.seq())) continue;
            for (var machine : stop.equipment()) {
                var e = machine.machine();
                for (var k :
                        InspectionSubmission.applicable(task, e.equipmentId(), e.useStatus())
                                .keySet())
                    omissions.add(new MissingItem(stop.seq(), e.equipmentId(), k.item(), k.code()));
            }
        }
        int abnormalTags =
                (int)
                        task.points().values().stream()
                                .filter(p -> "NFC_ABNORMAL".equals(p.status()))
                                .count();
        int done =
                store.db.queryForObject(
                        "select item_done from inspection.task where id=?",
                        Integer.class,
                        task.id());
        String kind =
                finish == null
                        ? "MISSED"
                        : finish.timing() == Timing.LATE ? "COMPLETED_LATE" : "COMPLETED";
        var result =
                new InspectionAssessment(
                        ids.newId(),
                        kind,
                        now,
                        finish == null ? null : finish.at(),
                        finish == null ? null : finish.timing().name(),
                        task.suspect(),
                        missing,
                        List.copyOf(omissions),
                        abnormalTags,
                        done + omissions.size(),
                        done,
                        flags.enabled("inspection.missed-penalty"));
        written(
                store.db.update(
                        """
                insert into inspection.assessment(id,task_id,kind,assessed_at,completed_at,executor_id,timing,
                    time_suspect,missed_points,missed_items,nfc_abnormal_count,item_total,item_done,penalty_enabled)
                values(?,?,?,?,?,?,?,?,cast(? as integer[]),cast(? as jsonb),?,?,?,?)
                """,
                        result.id(),
                        task.id(),
                        kind,
                        now,
                        result.completedAt(),
                        task.executor(),
                        result.timing(),
                        task.suspect(),
                        missing.toArray(Integer[]::new),
                        store.json.writeValueAsString(omissions),
                        abnormalTags,
                        result.itemTotal(),
                        done,
                        result.penaltyEnabled()));
        store.db.update(
                """
                update inspection.task_point set status='MISSED',version=version+1,updated_at=?,updated_by=?
                where task_id=? and status='PENDING'
                """,
                now,
                finish == null ? null : finish.actor().userId(),
                task.id());
        penalty.evaluate(task, result);
        return result;
    }
}
