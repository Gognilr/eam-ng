package com.plant.eam.inspection.app;

import static com.plant.eam.inspection.domain.InspectionWindows.*;

import com.plant.eam.common.security.UserPrincipal;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

import tools.jackson.databind.ObjectMapper;

import java.time.*;
import java.util.*;

/** B03 §11。定时、手工重投与编辑即时补排共用计划锁、快照与窗口唯一键。 */
@Service
public class InspectionGeneration {
    private final PlanStore plans;
    private final TaskStore tasks;
    private final TaskMaterial material;
    private final InspectionCalendar calendar;
    private final InspectionAccess access;
    private final ObjectMapper json;

    InspectionGeneration(
            PlanStore plans,
            TaskStore tasks,
            TaskMaterial material,
            InspectionCalendar calendar,
            InspectionAccess access,
            ObjectMapper json) {
        this.plans = plans;
        this.tasks = tasks;
        this.material = material;
        this.calendar = calendar;
        this.access = access;
        this.json = json;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public int fill(UUID id) {
        var plan = plans.find(id, true);
        if (!plan.active() || plans.stopped(plan.id())) return 0;
        var now = access.now();
        return issue(plan, now, List.of(), null);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    int issue(
            PlanStore.Plan plan,
            OffsetDateTime now,
            List<TaskStore.Pending> replaced,
            UserPrincipal user) {
        var d = plan.definition();
        var until = now.plus(HORIZON);
        // 已开窗但尚未开始的原件，仅允许原起点仍命中新周期且新窗未过期时重发，不倒补其他历史。
        var sameStart = new HashSet<Instant>();
        var from = now;
        for (var old : replaced) {
            sameStart.add(old.start().toInstant());
            if (old.start().isBefore(from)
                    && old.start().plusMinutes(d.windowMinutes()).isAfter(now)) from = old.start();
        }
        var schedule = calendar.schedule(d, from, until);
        if (!plan.active() || plans.stopped(plan.id())) return 0;
        var existing = tasks.existing(plan.id(), from, until);
        var windows =
                schedule.windows().stream()
                        .filter(
                                w ->
                                        plan.keepThrough() == null
                                                || w.start().isAfter(plan.keepThrough()))
                        .filter(
                                w ->
                                        !w.start().isBefore(now)
                                                || sameStart.contains(w.start().toInstant())
                                                        && w.start()
                                                                .plusMinutes(d.windowMinutes())
                                                                .isAfter(now))
                        .filter(w -> !existing.contains(w.start().toInstant()))
                        .toList();
        if (windows.isEmpty()) return 0;
        var snapshot = material.freeze(plan, schedule.shifts());
        plans.verifyRiskMaterial(plan.id(),snapshot);
        String payload = json.writeValueAsString(snapshot);
        int total = TaskMaterial.count(snapshot);
        var created = new ArrayList<UUID>();
        for (var window : windows) {
            var id =
                    tasks.append(
                            plan,
                            window,
                            snapshot,
                            payload,
                            total,
                            now,
                            user == null ? null : user.userId());
            if (id != null) created.add(id);
        }
        if (!created.isEmpty())
            access.record(
                    "task.generate",
                    PlanReferences.PLAN,
                    plan.id(),
                    user,
                    Map.of("planVersion", plan.version(), "tasks", created));
        return created.size();
    }
}
