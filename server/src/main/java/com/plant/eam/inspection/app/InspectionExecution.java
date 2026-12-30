package com.plant.eam.inspection.app;

import static com.plant.eam.inspection.api.ExecutionModel.*;
import static com.plant.eam.inspection.app.ExecutionInput.*;
import static com.plant.eam.inspection.app.ExecutionStore.*;
import static com.plant.eam.inspection.app.InspectionAccess.*;
import static com.plant.eam.inspection.app.PlanReferences.*;
import static com.plant.eam.inspection.domain.ExecutionRules.*;

import com.plant.eam.common.api.BizException;
import com.plant.eam.common.module.*;
import com.plant.eam.common.module.SyncOperationHandler.*;
import com.plant.eam.common.security.*;
import com.plant.eam.config.api.ParamApi;
import com.plant.eam.inspection.domain.InspectionErrors;
import com.plant.eam.notify.api.*;
import java.time.*;
import java.util.*;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@NoDataScope(reason = "执行只对当前原作业组或任岗、本人受信终端和已逐对象复核的任务开放，写事务随 P4 提交")
public class InspectionExecution {
    private final InspectionAccess access;
    private final FieldAccess field;
    private final ExecutionStore store;
    private final InspectionSubmission submissions;
    private final InspectionPhotos photos;
    private final InspectionAssessmentService assessments;
    private final NotifyApi notify;
    private final ApplicationEventPublisher events;
    private final ParamApi params;

    InspectionExecution(
            InspectionAccess access,
            FieldAccess field,
            ExecutionStore store,
            InspectionSubmission submissions,
            InspectionPhotos photos,
            InspectionAssessmentService assessments,
            NotifyApi notify,
            ApplicationEventPublisher events,
            ParamApi params) {
        this.access = access;
        this.field = field;
        this.store = store;
        this.submissions = submissions;
        this.photos = photos;
        this.assessments = assessments;
        this.notify = notify;
        this.events = events;
        this.params = params;
    }

    private int lateHours() {
        return params.requiredInteger("inspection.late-submit-hours");
    }

    private static boolean scans(String action) {
        return TAG.equals(action) || DAMAGE.equals(action);
    }

    private static boolean canSubmit(Task task, Point point, UserPrincipal user) {
        if (point == null || !point.visited()) return !task.plan().nfcRequired();
        return point.mine(user);
    }

    static List<String> taskActions(Task task, OffsetDateTime now, int lateHours) {
        if (!task.open()
                || now.isBefore(task.start())
                || now.isAfter(task.end().plusHours(lateHours))) return List.of();
        return List.of(task.started() == null ? START : FINISH);
    }

    static List<String> stopActions(Task task, int seq, UserPrincipal user, List<String> actions) {
        if (!actions.contains(FINISH) || task.submitted().contains(seq)) return List.of();
        var point = task.points().get(seq);
        if (point != null && !point.visited() && point.tag() != null && task.plan().nfcRequired())
            return List.of(TAG, DAMAGE);
        return canSubmit(task, point, user) ? List.of(SUBMIT) : List.of();
    }

    @Transactional
    public FieldTask fieldTask(UUID id) {
        var user = field.identity(null);
        access.checker.requireWrite(TASK, id);
        var task = store.load(id, true);
        field.require(task, user, task.plan().nfcRequired());
        var refreshed = submissions.current(task, store, false);
        var now = access.now();
        var taskActions = taskActions(task, now, lateHours());
        var history = new InspectionSubmission.History();
        var stops = new ArrayList<FieldStop>();
        for (var stop : task.snapshot().target().stops()) {
            var point = task.points().get(stop.seq());
            boolean submitted = task.submitted().contains(stop.seq());
            var actions = stopActions(task, stop.seq(), user, taskActions);
            var machines = new ArrayList<FieldMachine>();
            if (actions.contains(SUBMIT))
                for (var e : stop.equipment())
                    machines.add(submissions.field(task, refreshed.get(e), now, history));
            stops.add(
                    new FieldStop(
                            stop.seq(),
                            point == null ? null : point.id(),
                            stop.checkpointId(),
                            stop.name(),
                            submitted,
                            List.copyOf(machines),
                            List.copyOf(actions)));
        }
        field.require(task, field.identity(null), task.plan().nfcRequired());
        submissions.recheck(history);
        if (user != access.actor()) throw denied();
        var items =
                stops.stream()
                        .flatMap(s -> s.machines().stream())
                        .flatMap(m -> m.items().stream())
                        .toList();
        return new FieldTask(
                id,
                task.planVersion(),
                task.version(),
                task.status(),
                task.start(),
                task.end(),
                task.plan().nfcRequired(),
                InspectionPayload.options(task.snapshot().options(), items),
                List.copyOf(stops),
                taskActions);
    }

    private Task authorize(
            SyncExecutionContext context, Operation op, ExecutionInput input, boolean lock) {
        if (context == null) throw denied();
        var actor = field.identity(context);
        if (!access.checker.canRead(TASK, op.entityId())) throw missing();
        var task = store.load(op.entityId(), lock);
        field.require(task, actor, scans(op.operationCode()) || task.plan().nfcRequired());
        if (task.planVersion() != input.planVersion()) throw changed();
        if (input.seq() > 0) {
            var stop = task.stop(input.seq());
            var point = task.points().get(stop.seq());
            if (!Objects.equals(input.point(), point == null ? null : point.id())) throw missing();
            if (SUBMIT.equals(op.operationCode())) {
                var ids = new HashSet<UUID>();
                for (var m : stop.equipment()) ids.add(m.machine().equipmentId());
                if (!ids.equals(input.machines().keySet())) throw missing();
                for (var m : input.machines().values()) {
                    if (m.run() == null) continue;
                    access.require("asset:run-event:record");
                    access.require("asset:equipment:view");
                    field.write(EQUIP, m.id());
                }
            }
        }
        if (field.identity(context) != actor) throw denied();
        return task;
    }

    ScopeDecision scope(String code, SyncExecutionContext context, Operation op) {
        try {
            // 重放仅核身份、动作和对象，不用已经变化的任务状态隐藏原终态。
            authorize(context, op, ExecutionInput.parse(code, op), false);
            return new ScopeDecision(true, null, null);
        } catch (BizException rejected) {
            return new ScopeDecision(false, rejected.code(), rejected.getMessage());
        }
    }

    private Action check(
            Task task, Operation op, ExecutionInput in, OffsetDateTime now, boolean suspect) {
        var actor = access.actor();
        var at = micros(op.deviceTime());
        if (!task.open() || START.equals(op.operationCode()) != (task.started() == null))
            throw stage();
        if (now.isBefore(task.start()) || at.isBefore(task.start()))
            throw new BizException(InspectionErrors.WINDOW);
        var timing = timing(task.end(), at, now, lateHours(), suspect);
        var a = new Action(task, actor, op, in, at, now, suspect, timing);
        if (FINISH.equals(a.code())
                && (suspect
                        || at.isAfter(task.end()) && !now.isAfter(task.end())
                        || task.latest() != null && at.isBefore(task.latest())))
            throw new BizException(InspectionErrors.WINDOW);
        if (in.seq() > 0) {
            store.requirePoint(task, in.seq(), in.point());
            if (task.submitted().contains(in.seq())) throw stage();
            var point = a.point();
            if (scans(a.code())) {
                if (point == null || point.visited() || !task.plan().nfcRequired()) throw stage();
                requireTag(point.tag(), in.uid(), in.reason(), in.photos());
            } else if (!canSubmit(task, point, actor)
                    || point != null
                            && point.time() != null
                            && at.isBefore(point.time())
                            && !task.suspect()) {
                throw new BizException(InspectionErrors.TAG);
            }
        }
        if (!suspect && !task.suspect() && task.started() != null && at.isBefore(task.started()))
            throw stage();
        return a;
    }

    Decision apply(String code, SyncExecutionContext context, Operation op, boolean timeSuspect) {
        Action a;
        List<InspectionSubmission.MachineRows> batch;
        try {
            var input = ExecutionInput.parse(code, op);
            var task = authorize(context, op, input, true);
            a = check(task, op, input, access.now(), timeSuspect);
            var refreshed = submissions.current(task, store, SUBMIT.equals(code));
            batch = SUBMIT.equals(code) ? submissions.prepare(a, refreshed) : List.of();
            photos.verify(input.photos());
        } catch (BizException failure) {
            return new Decision(Decision.Status.REJECTED, failure.code(), failure.getMessage());
        }
        // 首次业务写之后一律让异常冒泡，由 P4 统一回滚和保留待核证据。
        var task = a.task();
        if (!"MISSED".equals(task.status())
                && a.received().isAfter(task.end())
                && a.timing() != Timing.DELAYED_UPLOAD) assessments.miss(task, a.received());
        store.append(a);
        photos.bind(a);
        boolean same = false;
        switch (code) {
            case START -> store.progress(a, 0, 0, 0, false);
            case TAG, DAMAGE -> checkin(a);
            case SUBMIT -> {
                if (a.point() != null && !a.point().visited()) store.visit(a, false);
                var result = submissions.write(a, batch);
                same = result.same();
                store.progress(a, result.done(), result.abnormal(), result.delta(), same);
            }
            case FINISH -> assessments.finish(a);
            default -> throw bad();
        }
        access.record(
                code.substring("insp.".length()),
                TASK,
                task.id(),
                a.actor(),
                Map.of("opId", a.id(), "seq", a.input().seq(), "timeSuspect", timeSuspect));
        access.guard(
                a.actor(),
                FieldAccess.EXECUTE,
                () -> {
                    var current = authorize(context, op, a.input(), false);
                    if ("CANCELLED".equals(current.status())
                            || !Objects.equals(task.snapshot(), current.snapshot()))
                        throw changed();
                });
        return new Decision(
                Decision.Status.APPLIED,
                null,
                timeSuspect ? "已记录，终端时间存疑" : same ? "已记录，连续同值请核对" : "已记录");
    }

    private void checkin(Action a) {
        var previous =
                a.task().points().values().stream()
                        .filter(p -> p.time() != null)
                        .max(Comparator.comparing(Point::time))
                        .orElse(null);
        boolean fast =
                previous != null
                        && tooFast(
                                previous.time(),
                                a.at(),
                                previous.seq() + 1 == a.input().seq()
                                        ? a.stop().minSecFromPrev()
                                        : null,
                                a.task().snapshot().target().minPointIntervalSec());
        store.visit(a, fast);
        store.progress(a, 0, 0, 0, fast);
        if (DAMAGE.equals(a.code())) {
            var event = new TagAbnormal(a.id(), a.task().id(), a.point().checkpoint(), a.at());
            notify.publishEvent(
                    new NotifyEventCommand(
                            event.opId(),
                            TagAbnormal.TYPE,
                            Map.of("ownerOrgId", a.stop().ownerOrgId()),
                            POINT,
                            event.checkpointId()));
            events.publishEvent(event);
        }
    }
}
