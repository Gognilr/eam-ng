package com.plant.eam.inspection.app;

import static com.plant.eam.inspection.api.ExecutionModel.*;
import static com.plant.eam.inspection.api.InspectionModel.*;
import static com.plant.eam.inspection.api.PlanModel.*;
import static com.plant.eam.inspection.app.ExecutionStore.*;
import static com.plant.eam.inspection.app.InspectionAccess.*;
import static com.plant.eam.inspection.domain.CheckRules.*;
import static com.plant.eam.inspection.domain.ExecutionRules.*;

import com.plant.eam.asset.api.*;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.NoDataScope;
import com.plant.eam.config.api.ParamApi;
import com.plant.eam.inspection.domain.InspectionErrors;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.*;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
@NoDataScope(reason = "仅在已核所属的锁定任务内按冻结成员和实时实物处理。序列读数按原设备三维范围及当前设备权限隔离")
class InspectionSubmission {
    private final JdbcTemplate db;
    private final TaskMaterial material;
    private final ParamApi params;
    private final RuntimeApi runtime;
    private final InspectionRunSource source;
    private final ApplicationEventPublisher events;
    private final InspectionAccess access;
    private final InspectionTasks visible;

    InspectionSubmission(
            JdbcTemplate db,
            TaskMaterial material,
            ParamApi params,
            RuntimeApi runtime,
            InspectionRunSource source,
            ApplicationEventPublisher events,
            InspectionAccess access,
            InspectionTasks visible) {
        this.db = db;
        this.material = material;
        this.params = params;
        this.runtime = runtime;
        this.source = source;
        this.events = events;
        this.access = access;
        this.visible = visible;
    }

    record Key(UUID item, String code) {}

    record Entry(CheckItem item, Reading row, ResultLevel result) {}

    record MachineRows(
            TaskEquipment equipment,
            ExecutionInput.Machine machine,
            int initial,
            List<Entry> rows) {}

    record Result(int done, int abnormal, int delta, boolean same) {}

    static Map<Key, CheckItem> applicable(Task task, UUID equipment, String state) {
        Map<Key, CheckItem> result = new LinkedHashMap<>();
        for (var item : task.items(equipment)) {
            var d = item.item();
            if (!applies(d.enabled(), d.applicableStates(), state)) continue;
            if (d.points().isEmpty()) result.put(new Key(item.id(), null), item);
            else for (var p : d.points()) result.put(new Key(item.id(), p.code()), item);
        }
        return result;
    }

    private void requireState(Action a, EquipmentChoice current, ExecutionInput.Machine input) {
        var run = input.run();
        if (run == null) {
            if (!current.useStatus().equals(input.state().name()))
                throw new BizException(InspectionErrors.STATE);
            return;
        }
        boolean starting = run.type() == RunEventType.START;
        if (a.suspect()
                || a.at().isAfter(a.received())
                || run.version() != current.version()
                || !(starting ? "STANDBY" : "RUNNING").equals(current.useStatus())
                || input.state() != (starting ? UseState.RUNNING : UseState.STANDBY))
            throw new BizException(InspectionErrors.STATE);
        access.require("asset:run-event:record");
        access.require("asset:equipment:view");
        access.checker.requireWrite(EQUIP, current.equipmentId());
    }

    Map<TaskEquipment, TaskEquipment> current(Task task, ExecutionStore store, boolean submitting) {
        if (submitting) {
            // 整单复核会持有实物共享锁。启停可能升级为写锁，故先按同一顺序取得跨任务的实物串行锁。
            var ids =
                    task.snapshot().target().stops().stream()
                            .flatMap(s -> s.equipment().stream())
                            .map(e -> e.machine().equipmentId())
                            .distinct()
                            .sorted()
                            .toList();
            for (var id : ids)
                db.queryForList(
                        "select pg_advisory_xact_lock(hashtextextended(cast(? as text),1))", id);
        }
        var refreshed = new HashMap<TaskEquipment, TaskEquipment>();
        material.current(task, store, refreshed);
        return refreshed;
    }

    List<MachineRows> prepare(Action a, Map<TaskEquipment, TaskEquipment> refreshed) {
        var task = a.task();
        var members =
                a.stop().equipment().stream()
                        .sorted(Comparator.comparing(m -> m.machine().equipmentId()))
                        .toList();
        if (members.size() != a.input().machines().size()) throw invalid();
        var result = new ArrayList<MachineRows>();
        for (var original : members) {
            var id = original.machine().equipmentId();
            var machine = a.input().machines().get(id);
            if (machine == null) throw missing();
            var current = refreshed.get(original);
            if (current == null) throw missing();
            requireState(a, current.machine(), machine);
            var initial = applicable(task, id, original.machine().useStatus()).size();
            var required = applicable(task, id, machine.state().name());
            var rows = new ArrayList<Entry>();
            for (var value : machine.readings()) {
                var row = value.row();
                var item = required.remove(new Key(row.checkItemId(), row.pointCode()));
                if (item == null) throw invalid();
                rows.add(
                        new Entry(
                                item,
                                row,
                                level(item.item(), row, task.snapshot().options(), value.batch())));
            }
            if (!required.isEmpty()) throw invalid();
            result.add(new MachineRows(current, machine, initial, List.copyOf(rows)));
        }
        for (var id :
                result.stream()
                        .flatMap(m -> m.rows().stream())
                        .map(r -> r.row().id())
                        .sorted()
                        .toList()) {
            db.queryForList(
                    "select pg_advisory_xact_lock(hashtextextended(cast(? as text),2))", id);
            if (!db.queryForList("select id from inspection.record_key where id=?", UUID.class, id)
                    .isEmpty()) throw stage();
        }
        return List.copyOf(result);
    }

    private void confirm(Action a, MachineRows m) {
        var input = m.machine();
        var run = input.run();
        var current = m.equipment().machine();
        written(
                db.update(
                        """
                insert into inspection.submission_machine(op_id,equipment_id,before_state,equip_state,
                    equipment_version,run_event,expected) values(?,?,?,?,?,?,?)
                """,
                        a.id(),
                        input.id(),
                        current.useStatus(),
                        input.state().name(),
                        current.version(),
                        run == null ? null : run.type().name(),
                        m.rows().size()));
        if (run == null) return;
        var cmd =
                new RunEventCmd(
                        input.id(),
                        run.version(),
                        run.type(),
                        a.at(),
                        RunEventSource.INSPECTION,
                        PlanReferences.TASK,
                        a.task().id(),
                        a.id(),
                        a.at(),
                        null);
        source.confirm(cmd, a.actor().userId());
        runtime.recordRunEvent(cmd);
        if (!material.refresh(m.equipment()).machine().useStatus().equals(input.state().name()))
            throw new BizException(InspectionErrors.STATE);
    }

    private record Prior(UUID task, LastReading value) {}

    static final class History {
        final Map<UUID, Optional<TaskSnapshot>> sources = new HashMap<>();
    }

    void recheck(History history) {
        history.sources.forEach(
                (id, snapshot) -> {
                    if (snapshot.isPresent() && !snapshot.equals(visible.visibleSnapshot(id)))
                        throw missing();
                });
    }

    // 同编号改量纲或迁移实物后，不能把原数值套到另一地点或另一测量定义上。
    private static boolean comparable(
            TaskSnapshot prior, TaskEquipment equipment, CheckItem item, String code) {
        var ref = TaskMaterial.reference(equipment);
        return prior.target().stops().stream()
                        .flatMap(s -> s.equipment().stream())
                        .anyMatch(e -> ref.equals(TaskMaterial.reference(e)))
                && prior.checks().stream()
                        .filter(c -> ref.id().equals(c.equipmentId()))
                        .flatMap(c -> c.items().stream())
                        .anyMatch(
                                old ->
                                        old.id().equals(item.id())
                                                && old.version() == item.version()
                                                && old.item().itemType() == item.item().itemType()
                                                && old.item().code().equals(item.item().code())
                                                && Objects.equals(
                                                        old.item().unitCode(),
                                                        item.item().unitCode())
                                                && (code == null
                                                        ? old.item().points().isEmpty()
                                                        : old.item().points().stream()
                                                                .anyMatch(
                                                                        p ->
                                                                                code.equals(
                                                                                        p
                                                                                                .code()))));
    }

    private List<LastReading> history(
            TaskEquipment equipment,
            Key key,
            CheckItem item,
            OffsetDateTime at,
            int count,
            History history) {
        if (count <= 0) return List.of();
        var prior =
                db.query(
                        """
                select task_id,value_num,value_int,record_at from inspection.record
                where equipment_id=? and check_item_id=? and point_code is not distinct from cast(? as varchar)
                and record_at<=? and not time_suspect and task_id is not null
                order by record_at desc,id desc limit ?
                """,
                        (r, n) ->
                                new Prior(
                                        r.getObject(1, UUID.class),
                                        new LastReading(
                                                key.item(),
                                                key.code(),
                                                r.getBigDecimal(2),
                                                r.getObject(3, Integer.class),
                                                r.getObject(4, OffsetDateTime.class))),
                        equipment.machine().equipmentId(),
                        key.item(),
                        key.code(),
                        at,
                        count);
        var result = new ArrayList<LastReading>();
        for (var p : prior) {
            var source = history.sources.computeIfAbsent(p.task(), visible::visibleSnapshot);
            if (source.isEmpty() || !comparable(source.get(), equipment, item, key.code())) break;
            result.add(p.value());
        }
        return result;
    }

    FieldMachine field(Task task, TaskEquipment current, OffsetDateTime now, History history) {
        var machine = current.machine();
        var selection = applicable(task, machine.equipmentId(), machine.useStatus());
        return new FieldMachine(
                machine,
                "UNDER_REPAIR".equals(machine.useStatus()) ? "UNDER_REPAIR" : null,
                selection.values().stream().distinct().toList(),
                lastReadings(task, current, now, history));
    }

    List<LastReading> lastReadings(
            Task task, TaskEquipment current, OffsetDateTime now, History history) {
        var machine = current.machine();
        var selection = applicable(task, machine.equipmentId(), machine.useStatus());
        var last = new ArrayList<LastReading>();
        selection.forEach(
                (key, item) -> {
                    if (item.item().itemType() == CheckType.MEASURE
                            || item.item().itemType() == CheckType.COUNT)
                        last.addAll(history(current, key, item, now, 1, history));
                });
        return List.copyOf(last);
    }

    private static BigDecimal value(BigDecimal num, Integer count) {
        return count == null ? num : BigDecimal.valueOf(count);
    }

    Result write(Action a, List<MachineRows> machines) {
        int threshold = params.requiredInteger("inspection.same-value-streak");
        if (threshold <= 0) throw invalid();
        int done = 0, abnormal = 0, delta = 0;
        boolean anySame = false;
        var history = new History();
        for (var m : machines) {
            confirm(a, m);
            delta += m.rows().size() - m.initial();
            for (var entry : m.rows()) {
                var row = entry.row();
                var numeric = value(row.valueNum(), row.valueInt());
                boolean same =
                        numeric != null
                                && !a.suspect()
                                && repeated(
                                        numeric,
                                        history(
                                                        m.equipment(),
                                                        new Key(row.checkItemId(), row.pointCode()),
                                                        entry.item(),
                                                        a.at(),
                                                        threshold - 1,
                                                        history)
                                                .stream()
                                                .map(p -> value(p.valueNum(), p.valueInt()))
                                                .toList(),
                                        threshold);
                insert(a, m, entry, same);
                done++;
                anySame |= same;
                if (entry.result() != ResultLevel.NORMAL) {
                    abnormal++;
                    events.publishEvent(
                            new RecordFound(
                                    row.id(),
                                    a.at(),
                                    a.task().id(),
                                    a.id(),
                                    m.machine().id(),
                                    row.checkItemId(),
                                    row.pointCode(),
                                    entry.result()));
                } else if (entry.item().item().itemType() == CheckType.MEASURE) {
                    events.publishEvent(
                            new AnomalyEventListener.MeasurementSaved(row.id(), a.at()));
                }
            }
        }
        return new Result(done, abnormal, delta, anySame);
    }

    private void insert(Action a, MachineRows m, Entry entry, boolean same) {
        var r = entry.row();
        var item = entry.item().item();
        written(
                db.update(
                        """
                insert into inspection.record_key(id,record_at,task_id,seq,equipment_id,check_item_id,point_code)
                values(?,?,?,?,?,?,?)
                """,
                        r.id(),
                        a.at(),
                        a.task().id(),
                        a.input().seq(),
                        m.machine().id(),
                        r.checkItemId(),
                        r.pointCode()));
        UUID[] photos = r.photos().stream().map(Photo::fileId).toArray(UUID[]::new);
        written(
                db.update(
                        """
                insert into inspection.record(id,record_at,received_at,task_id,task_point_id,seq,equipment_id,
                    check_item_id,item_code,item_type,point_code,layer,equip_state,value_num,value_int,value_text,
                    observe_result,phenomenon_code,level,leak_kind,photo_ids,person_id,device_id,op_id,owner_org_id,
                    unit_id,time_suspect,same_value_flag,item_version,unit_code)
                values(?,?,?,?,?,?,?, ?,?,?,?,?,?, ?,?,?,?,?,?,?, cast(? as uuid[]),?,?,?,?,?,?,?,?,?)
                """,
                        r.id(),
                        a.at(),
                        a.received(),
                        a.task().id(),
                        a.input().point(),
                        a.input().seq(),
                        m.machine().id(),
                        r.checkItemId(),
                        item.code(),
                        item.itemType().name(),
                        r.pointCode(),
                        item.layer().name(),
                        m.machine().state().name(),
                        r.valueNum(),
                        r.valueInt(),
                        r.valueText(),
                        r.observeResult(),
                        r.phenomenonCode(),
                        entry.result().name(),
                        Objects.toString(item.leakKind(), null),
                        photos,
                        a.actor().personId(),
                        a.actor().deviceId(),
                        a.id(),
                        a.task().plan().ownerOrgId(),
                        m.equipment().unitId(),
                        a.suspect(),
                        same,
                        entry.item().version(),
                        item.unitCode()));
    }
}
