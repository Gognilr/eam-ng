package com.plant.eam.inspection.app;

import static com.plant.eam.inspection.api.SwitchModel.*;
import static com.plant.eam.inspection.app.InspectionAccess.*;
import static com.plant.eam.inspection.app.PlanReferences.*;
import static com.plant.eam.inspection.domain.ExecutionRules.*;

import com.plant.eam.asset.api.*;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.*;
import com.plant.eam.config.api.ParamApi;
import com.plant.eam.inspection.api.InspectionModel.EquipmentChoice;
import com.plant.eam.inspection.app.ExecutionStore.Task;
import com.plant.eam.inspection.domain.*;
import java.time.*;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional
@NoDataScope(reason = "任务窗口按原作业组岗位、实物、点位和任务范围筛选，命令持任务锁并逐台核写范围")
public class SwitchService {
    private final InspectionAccess access;
    private final FieldAccess field;
    private final ExecutionStore store;
    private final TaskMaterial material;
    private final RuntimeApi runtime;
    private final ParamApi params;
    private final InspectionReceipts receipts;
    private final SwitchSource source;
    private final PlanReferences refs;
    private final InspectionAssetApi assets;

    SwitchService(
            InspectionAccess access,
            FieldAccess field,
            ExecutionStore store,
            TaskMaterial material,
            RuntimeApi runtime,
            ParamApi params,
            InspectionReceipts receipts,
            SwitchSource source,
            PlanReferences refs,
            InspectionAssetApi assets) {
        this.assets = assets;
        this.access = access;
        this.field = field;
        this.store = store;
        this.material = material;
        this.runtime = runtime;
        this.params = params;
        this.receipts = receipts;
        this.source = source;
        this.refs = refs;
    }

    private int late() {
        return params.requiredInteger("inspection.late-submit-hours");
    }

    private void check(Task task, UserPrincipal user, boolean nfc) {
        if (field.identity(null) != user
                || access.require("asset:run-event:record") != user
                || access.require("asset:equipment:view") != user) throw denied();
        field.require(task, user, nfc);
        if ("CANCELLED".equals(task.status())) throw missing();
    }

    private List<EquipmentChoice> machines(Task task, boolean lock) {
        material.verify(task.plan(), task.snapshot().target(), true);
        var stop = task.stop(1);
        var point = task.points().get(1);
        store.requirePoint(task, 1, point == null ? null : point.id());
        return stop.equipment().stream()
                .map(
                        original -> {
                            if (original.installationId() == null) throw changed();
                            var m = material.refresh(original).machine();
                            field.write(EQUIP, m.equipmentId());
                            if (lock && !m.equals(choice(access.machine(m.equipmentId(), true))))
                                throw changed();
                            return m;
                        })
                .toList();
    }

    private SwitchTask view(Task task, UserPrincipal user) {
        if (user == null) {
            access.require(VIEW);
            access.checker.requireRead(TASK, task.id());
            if (!refs.visible(task.plan(), task.snapshot().target())) throw missing();
        } else check(task, user, false);
        var receipt =
                store
                        .db
                        .query(
                                """
                select op_id,person_id,occurred_at,created_at,timing,outgoing,incoming,before_out,before_in,after_out,after_in
                from inspection.switch_record where task_id=?
                """,
                                (r, n) ->
                                        new SwitchReceipt(
                                                r.getObject(1, UUID.class),
                                                r.getObject(2, UUID.class),
                                                r.getObject(3, OffsetDateTime.class),
                                                r.getObject(4, OffsetDateTime.class),
                                                r.getString(5),
                                                r.getObject(6, UUID.class),
                                                r.getObject(7, UUID.class),
                                                r.getString(8),
                                                r.getString(9),
                                                r.getString(10),
                                                r.getString(11)),
                                task.id())
                        .stream()
                        .findFirst()
                        .orElse(null);
        var stop = task.stop(1);
        var point = task.points().get(1);
        var now = access.now();
        boolean active =
                user != null
                        && task.open()
                        && receipt == null
                        && !now.isAfter(task.end().plusHours(late()));
        var rows =
                active
                        ? machines(task, false)
                        : stop.equipment().stream().map(m -> m.machine()).toList();
        boolean allowed =
                active
                        && !now.isBefore(task.start())
                        && rows.stream()
                                .anyMatch(
                                        m ->
                                                "RUNNING".equals(m.useStatus())
                                                        && assets.switchReady(
                                                                m.equipmentId(), true))
                        && rows.stream()
                                .anyMatch(
                                        m ->
                                                "STANDBY".equals(m.useStatus())
                                                        && assets.switchReady(
                                                                m.equipmentId(), false));
        if (user != null) check(task, user, allowed && task.plan().nfcRequired());
        return new SwitchTask(
                task.id(),
                task.version(),
                task.plan().name(),
                task.status(),
                task.start(),
                task.end(),
                point == null ? null : point.id(),
                stop.name(),
                task.plan().nfcRequired(),
                rows,
                receipt,
                allowed ? List.of("complete") : List.of());
    }

    public SwitchTask original(UUID id) {
        return view(store.load(id, false, true), null);
    }

    public List<SwitchTask> window() {
        return at(field.identity(null), access.now());
    }

    List<SwitchTask> at(UserPrincipal user, OffsetDateTime now) {
        var ids =
                store.db.queryForList(
                        """
                select id from inspection.task where target_kind='SWITCH' and not risk_check and withdrawn_at is null
                and window_end>=? and window_start<=? and (exec_org_id=? or exec_post_id is not null)
                order by window_start,id for share
                """,
                        UUID.class,
                        now.minusHours(params.requiredInteger("inspection.pull-past-hours")),
                        now.plusHours(params.requiredInteger("inspection.pull-future-hours")),
                        user.orgUnitId());
        var result = new ArrayList<SwitchTask>();
        for (var id : ids) {
            try {
                result.add(view(store.load(id, false, true), user));
            } catch (BizException unavailable) {
                /* 未获授或已换装的整项撤回 */
            }
        }
        if (user != field.identity(null)) throw denied();
        return List.copyOf(result);
    }

    public SwitchTask complete(UUID id, SwitchCommand c, UUID key) {
        var user = field.identity(null);
        var request = receipts.request(key, user, "insp.switch.complete", id, c);
        var task = store.load(id, true, true);
        check(task, user, false);
        if (request.replay() != null) return view(task, user);
        if (task.version() != c.version()) throw changed();
        if (!task.open()) throw ExecutionStore.stage();
        var now = access.now();
        var at = ExecutionStore.micros(c.occurredAt());
        if (at.isAfter(now) || at.isBefore(task.start()))
            throw new BizException(InspectionErrors.WINDOW);
        var time = timing(task.end(), at, now, late(), false);
        store.requirePoint(task, 1, c.taskPointId());
        var point = task.points().get(1);
        boolean scan = task.plan().nfcRequired() || c.uid() != null;
        check(task, user, scan);
        if (scan) requireTag(point == null ? null : point.tag(), c.uid(), null, List.of());
        var rows = machines(task, true);
        var out =
                rows.stream()
                        .filter(m -> m.equipmentId().equals(c.outgoing()))
                        .findFirst()
                        .orElseThrow(InspectionAccess::missing);
        var in =
                rows.stream()
                        .filter(m -> m.equipmentId().equals(c.incoming()))
                        .findFirst()
                        .orElseThrow(InspectionAccess::missing);
        if (out.version() != c.outVersion()
                || in.version() != c.inVersion()
                || !out.useStatus().equals(c.beforeOut())
                || !in.useStatus().equals(c.beforeIn())
                || !"STANDBY".equals(c.afterOut())
                || !"RUNNING".equals(c.afterIn())
                || !FieldRules.switchable(
                        c.outgoing(),
                        c.incoming(),
                        out.useStatus(),
                        in.useStatus(),
                        runtime.isRunning(c.outgoing()),
                        runtime.isRunning(c.incoming()))) throw changed();
        written(
                store.db.update(
                        """
                insert into inspection.switch_record(created_at,created_by,task_id,task_version,op_id,person_id,
                device_id,task_point_id,occurred_at,timing,outgoing,incoming,out_version,in_version,
                before_out,before_in,after_out,after_in) values (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                """,
                        now,
                        user.userId(),
                        id,
                        task.version(),
                        key,
                        user.personId(),
                        user.deviceId(),
                        c.taskPointId(),
                        at,
                        time.name(),
                        c.outgoing(),
                        c.incoming(),
                        c.outVersion(),
                        c.inVersion(),
                        c.beforeOut(),
                        c.beforeIn(),
                        c.afterOut(),
                        c.afterIn()));
        for (var machine : List.of(out, in)) {
            var cmd =
                    new RunEventCmd(
                            machine.equipmentId(),
                            machine.version(),
                            machine == out ? RunEventType.STOP : RunEventType.START,
                            at,
                            RunEventSource.SWITCH_TASK,
                            TASK,
                            id,
                            key,
                            at,
                            null);
            source.confirm(user.userId(), cmd);
            runtime.recordRunEvent(cmd);
        }
        if (point != null)
            written(
                    store.db.update(
                            """
                update inspection.task_point set status='DONE',checkin_at=?,nfc_uid_read=?,person_id=?,device_id=?,
                updated_at=?,updated_by=?,version=version+1 where id=? and task_id=? and checkin_at is null
                """,
                            scan ? at : null,
                            c.uid(),
                            user.personId(),
                            user.deviceId(),
                            now,
                            user.userId(),
                            point.id(),
                            id));
        written(
                store.db.update(
                        """
                update inspection.task set status=?,started_at=?,completed_at=?,executor_id=?,point_done=point_total,
                version=version+1,updated_at=?,updated_by=? where id=? and version=? and withdrawn_at is null
                """,
                        time == Timing.LATE ? "COMPLETED_LATE" : "COMPLETED",
                        at,
                        at,
                        user.personId(),
                        now,
                        user.userId(),
                        id,
                        c.version()));
        access.record("switch.complete", TASK, id, user, Map.of("operation", key, "timing", time));
        receipts.finish(request, id, task.version() + 1, now);
        access.guard(
                user,
                FieldAccess.EXECUTE,
                () -> {
                    check(task, user, scan);
                    machines(task, false);
                    if (runtime.isRunning(out.equipmentId())
                            || !runtime.isRunning(in.equipmentId())
                            || !c.afterOut()
                                    .equals(access.equipment.get(out.equipmentId()).useStatus())
                            || !c.afterIn()
                                    .equals(access.equipment.get(in.equipmentId()).useStatus()))
                        throw changed();
                });
        return view(store.load(id, false, true), user);
    }
}
