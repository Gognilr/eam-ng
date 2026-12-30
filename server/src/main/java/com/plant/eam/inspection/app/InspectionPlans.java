package com.plant.eam.inspection.app;

import static com.plant.eam.inspection.api.PlanModel.*;
import static com.plant.eam.inspection.app.InspectionAccess.*;
import static com.plant.eam.inspection.app.PlanReferences.*;

import com.plant.eam.common.*;
import com.plant.eam.common.security.*;
import com.plant.eam.inspection.app.PlanStore.Plan;
import java.time.*;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(readOnly = true)
@NoDataScope(reason = "日常计划按 INSP_PLAN 属地筛选、对象范围、原目标和新目标逐项复核，含幂等回读与提交前复查")
public class InspectionPlans {
    private static final int MAX_PAGE_SIZE = 500;

    private final PlanStore plans;
    private final TaskStore tasks;
    private final InspectionGeneration generation;
    private final InspectionAccess access;
    private final PlanReferences refs;
    private final InspectionReceipts receipts;
    private final InspectionDirectory directory;
    private final InspectionCalendar calendar;
    private final Ids ids;

    InspectionPlans(
            PlanStore plans,
            TaskStore tasks,
            InspectionGeneration generation,
            InspectionAccess access,
            PlanReferences refs,
            InspectionReceipts receipts,
            InspectionDirectory directory,
            InspectionCalendar calendar,
            Ids ids) {
        this.plans = plans;
        this.tasks = tasks;
        this.generation = generation;
        this.access = access;
        this.refs = refs;
        this.receipts = receipts;
        this.directory = directory;
        this.calendar = calendar;
        this.ids = ids;
    }

    public InspectionShifts shifts(UUID ownerOrgId) {
        var actor = access.require(EDIT);
        access.owner(PLAN, ownerOrgId, false);
        directory.org(ownerOrgId, false, false);
        var result = new InspectionShifts(calendar.shifts(ownerOrgId));
        access.owner(PLAN, ownerOrgId, false);
        if (access.require(EDIT) != actor) throw denied();
        return result;
    }

    private boolean visible(Plan plan) {
        return access.checker.canRead(PLAN, plan.id())
                && refs.visible(plan.definition(), plan.target());
    }

    private Plan checked(UUID id, boolean write) {
        directory.check(PLAN, id, write);
        var plan = plans.find(id, write);
        if (!visible(plan)) throw missing();
        if (write) access.owner(PLAN, plan.definition().ownerOrgId(), true);
        return plan;
    }

    private PlanView view(Plan p) {
        var d = p.definition();
        var actions = new ArrayList<String>();
        if (directory.writable(PLAN, d.ownerOrgId())) {
            if (!plans.risk(p.id())) actions.add("edit");
            actions.add(p.reason() == null ? "pause" : "resume");
            if (d.unitId() != null)
                actions.add(p.unitReason() == null ? "pause-by-unit" : "resume-by-unit");
        }
        var result =
                new PlanView(
                        p.id(),
                        p.version(),
                        d,
                        p.target().name(),
                        p.reason() != null,
                        p.reason(),
                        p.unitReason() != null,
                        p.unitReason(),
                        tasks.pendingCount(p.id(), access.now()),
                        p.keepThrough(),
                        List.copyOf(actions));
        if (!visible(p) || plans.find(p.id(), false).version() != p.version()) throw missing();
        return result;
    }

    public PlanView get(UUID id) {
        var actor = access.require(EDIT);
        var result = view(checked(id, false));
        if (access.require(EDIT) != actor) throw denied();
        return result;
    }

    public PageResult<PlanView> list(
            String q,
            UUID unit,
            UUID team,
            UUID post,
            Boolean enabled,
            Boolean paused,
            int page,
            int size) {
        if (page < 1 || size < 1 || size > MAX_PAGE_SIZE) throw bad();
        var user = access.require(EDIT);
        var scope = access.scope(PLAN, false);
        var rows =
                plans.search(scope, q, unit, team, post, enabled, paused).stream()
                        .filter(this::visible)
                        .toList();
        var result =
                rows.stream().skip(((long) page - 1) * size).limit(size).map(this::view).toList();
        if (user != access.require(EDIT)
                || !new HashSet<>(scope.grants())
                        .equals(new HashSet<>(access.scope(PLAN, false).grants()))) throw denied();
        return new PageResult<>(result, rows.size(), page, size);
    }

    private void guard(Plan plan, UserPrincipal user) {
        access.guard(
                user,
                EDIT,
                () -> {
                    if (!visible(plan)) throw missing();
                    access.checker.requireWrite(PLAN, plan.id());
                    access.owner(PLAN, plan.definition().ownerOrgId(), true);
                });
    }

    private PlanView replay(InspectionReceipts.Request request) {
        var r = request.replay();
        var plan = checked(r.id(), true);
        if (plan.version() != r.version()) throw changed();
        guard(plan, request.actor());
        return view(plan);
    }

    private List<TaskStore.Pending> pending(Plan old, OffsetDateTime now) {
        var rows = tasks.pending(old.id(), now);
        for (var task : rows) {
            var snapshot = task.snapshot();
            access.owner(PLAN, snapshot.definition().ownerOrgId(), true);
            if (!refs.visible(snapshot.definition(), snapshot.target())) throw missing();
        }
        return rows;
    }

    private void withdraw(
            UUID id,
            List<TaskStore.Pending> rows,
            UserPrincipal actor,
            OffsetDateTime now,
            String reason) {
        for (var row : rows) tasks.withdraw(id, row, actor.userId(), now, reason);
        if (!rows.isEmpty())
            access.record(
                    "task.withdraw",
                    PLAN,
                    id,
                    actor,
                    Map.of(
                            "reason",
                            reason,
                            "tasks",
                            rows.stream().map(TaskStore.Pending::id).toList()));
    }

    @Transactional
    public PlanView write(UUID id, PlanWrite body, UUID key) {
        version(id, body.version());
        if ((id == null) != (body.pending() == null)) throw bad();
        var user = access.require(EDIT);
        var request = receipts.request(key, user, "plan.save", id, body);
        plans.serializeChanges();
        if (request.replay() != null) return replay(request);
        var old = id == null ? null : checked(id, true);
        if (old != null && (plans.risk(old.id()) || old.version() != body.version()))
            throw changed();
        var d = body.definition();
        if (old != null
                && old.unitReason() != null
                && !Objects.equals(old.definition().unitId(), d.unitId())) throw changed();
        var target = refs.capture(d);
        if (d.unitId() != null
                && (old == null || !d.unitId().equals(old.definition().unitId()))
                && plans.unitPaused(d.unitId())) throw changed();
        var now = access.now();
        var rows = old == null ? List.<TaskStore.Pending>of() : pending(old, now);
        boolean regenerate = body.pending() == PendingChoice.REGENERATE;
        var keep = !regenerate && !rows.isEmpty() ? rows.getLast().start() : null;
        var plan =
                new Plan(
                        old == null ? ids.newId() : old.id(),
                        old == null ? 0 : old.version() + 1,
                        d,
                        target,
                        old == null ? null : old.reason(),
                        old == null ? null : old.unitReason(),
                        keep);
        plans.save(plan, user.userId(), now);
        if (regenerate) withdraw(plan.id(), rows, user, now, "REGENERATE");
        generation.issue(plan, now, regenerate ? rows : List.of(), user);
        access.record(
                "plan.save",
                PLAN,
                plan.id(),
                user,
                old == null
                        ? Map.of("after", d)
                        : Map.of(
                                "before",
                                old.definition(),
                                "after",
                                d,
                                "pending",
                                body.pending(),
                                "version",
                                plan.version()));
        receipts.finish(request, plan.id(), plan.version(), now);
        guard(plan, user);
        return view(plan);
    }

    private void reason(boolean pause, String reason) {
        if (pause ? reason == null || reason.isBlank() : reason != null) throw bad();
    }

    private PlanView change(
            Plan old, UserPrincipal user, boolean unit, String reason, OffsetDateTime now) {
        boolean pause = reason != null;
        if (pause == ((unit ? old.unitReason() : old.reason()) != null)) throw changed();
        var updated =
                new Plan(
                        old.id(),
                        old.version() + 1,
                        old.definition(),
                        old.target(),
                        unit ? old.reason() : reason,
                        unit ? reason : old.unitReason(),
                        null);
        var rows = pause ? pending(old, now) : List.<TaskStore.Pending>of();
        plans.save(updated, user.userId(), now);
        if (pause) withdraw(old.id(), rows, user, now, unit ? "UNIT_PAUSED" : "PAUSED");
        else if (updated.active()) generation.issue(updated, now, List.of(), user);
        access.record(
                pause ? "plan.pause" : "plan.resume",
                PLAN,
                old.id(),
                user,
                Map.of(
                        "byUnit",
                        unit,
                        "reason",
                        Objects.toString(reason, ""),
                        "version",
                        updated.version()));
        guard(updated, user);
        return view(updated);
    }

    @Transactional
    public PlanView action(UUID id, PlanAction body, boolean pause, UUID key) {
        var user = access.require(EDIT);
        reason(pause, body.reason());
        var request = receipts.request(key, user, pause ? "plan.pause" : "plan.resume", id, body);
        plans.serializeChanges();
        if (request.replay() != null) return replay(request);
        var old = checked(id, true);
        if (old.version() != body.version()) throw changed();
        var now = access.now();
        var result = change(old, user, false, body.reason(), now);
        receipts.finish(request, id, result.version(), now);
        return result;
    }

    @Transactional
    public List<PlanView> byUnit(UnitPlanAction body, boolean pause, UUID key) {
        var user = access.require(EDIT);
        reason(pause, body.reason());
        var request =
                receipts.request(key, user, pause ? "plan.unit.pause" : "plan.unit.resume", body);
        plans.serializeChanges();
        var unit = directory.location(body.unitId(), true);
        if (!"UNIT".equals(unit.nodeType())) throw bad();
        access.owner(PLAN, unit.effectiveOwnerOrgId(), true);
        var versions = new HashMap<UUID, Integer>();
        for (var revision : body.plans()) {
            if (versions.put(revision.id(), revision.version()) != null) throw bad();
            directory.check(PLAN, revision.id(), true);
        }
        var all = plans.byUnit(body.unitId()).stream().map(id -> checked(id, true)).toList();
        if (all.size() != versions.size()) throw changed();
        boolean replay = request.replay() != null;
        if (replay && !body.unitId().equals(request.replay().id())) throw changed();
        for (var plan : all) {
            if (!unit.effectiveOwnerOrgId().equals(plan.definition().ownerOrgId())) throw missing();
            var version = versions.get(plan.id());
            if (version == null || plan.version() != version + (replay ? 1 : 0)) throw changed();
        }
        var now = access.now();
        var result = new ArrayList<PlanView>();
        for (var plan : all) {
            if (replay) {
                guard(plan, user);
                result.add(view(plan));
            } else result.add(change(plan, user, true, body.reason(), now));
        }
        if (!replay) receipts.finish(request, body.unitId(), all.size(), now);
        return List.copyOf(result);
    }
}
