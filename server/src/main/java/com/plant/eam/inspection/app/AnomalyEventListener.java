package com.plant.eam.inspection.app;

import static com.plant.eam.inspection.api.AnomalyModel.*;
import static com.plant.eam.inspection.api.ExecutionModel.*;
import static com.plant.eam.inspection.api.InspectionModel.*;
import static com.plant.eam.inspection.api.PlanModel.*;
import static com.plant.eam.inspection.app.AnomalyStore.*;
import static com.plant.eam.inspection.app.InspectionAccess.*;

import com.plant.eam.common.security.NoDataScope;
import com.plant.eam.config.api.ParamApi;
import com.plant.eam.inspection.app.AnomalyIntake.Finding;
import com.plant.eam.inspection.domain.AnomalyRules;
import java.time.OffsetDateTime;
import java.util.*;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.*;

/** 原记录插入后同步办理。只接受本模块匹配操作、任务、设备和发生时间的不可变原件。 */
@Component
@NoDataScope(reason = "同步订阅限已核执行人、任务、操作及真实记录，趋势逐条核原任务范围，来源失效即中断")
@Transactional(propagation = Propagation.MANDATORY)
class AnomalyEventListener {
    record MeasurementSaved(UUID recordId, OffsetDateTime recordAt) {}

    private final AnomalyStore store;
    private final InspectionTasks tasks;
    private final InspectionAccess access;
    private final AnomalyIntake intake;
    private final ParamApi params;

    AnomalyEventListener(
            AnomalyStore store,
            InspectionTasks tasks,
            InspectionAccess access,
            AnomalyIntake intake,
            ParamApi params) {
        this.store = store;
        this.tasks = tasks;
        this.access = access;
        this.intake = intake;
        this.params = params;
    }

    private boolean processed(UUID record) {
        return !store.db
                .queryForList(
                        "select id from inspection.anomaly_occurrence where record_id=?",
                        UUID.class,
                        record)
                .isEmpty();
    }

    private InspectionReading original(UUID key, OffsetDateTime at) {
        return store
                .db
                .query(
                        """
                select r.* from inspection.record_key k join inspection.record r on r.id=k.id and r.record_at=k.record_at
                  and r.task_id=k.task_id and r.equipment_id=k.equipment_id and r.check_item_id=k.check_item_id
                  and r.seq=k.seq and r.point_code is not distinct from k.point_code
                join inspection.execution e on e.op_id=r.op_id and e.task_id=r.task_id and e.seq=r.seq
                  and e.person_id=r.person_id and e.device_id=r.device_id and e.action='insp.record.submit'
                where k.id=? and r.record_at=?
                """,
                        InspectionRecords::mapReading,
                        key,
                        at)
                .stream()
                .findFirst()
                .orElseThrow(InspectionAccess::missing);
    }

    private record Source(
            InspectionReading row, TaskEquipment machine, CheckItem item, UUID user) {}

    private Source source(InspectionReading r) {
        var snap = tasks.visibleSnapshot(r.taskId()).orElseThrow(InspectionAccess::missing);
        var machine =
                snap.target().stops().stream()
                        .filter(s -> s.seq() == r.seq())
                        .flatMap(s -> s.equipment().stream())
                        .filter(m -> m.machine().equipmentId().equals(r.equipmentId()))
                        .findFirst()
                        .orElseThrow(InspectionAccess::missing);
        var item =
                snap.checks().stream()
                        .filter(c -> r.equipmentId().equals(c.equipmentId()))
                        .flatMap(c -> c.items().stream())
                        .filter(i -> i.id().equals(r.checkItemId()))
                        .findFirst()
                        .orElseThrow(InspectionAccess::missing);
        if (!r.ownerOrgId().equals(snap.definition().ownerOrgId())
                || !r.itemCode().equals(item.item().code())
                || r.itemType() != item.item().itemType()
                || (r.pointCode() == null
                        ? !item.item().points().isEmpty()
                        : item.item().points().stream()
                                .noneMatch(p -> p.code().equals(r.pointCode())))) throw missing();
        var user =
                store.db.queryForObject(
                        "select actor_id from inspection.execution where op_id=?",
                        UUID.class,
                        r.opId());
        return new Source(r, machine, item, user);
    }

    private void requireOrigin(Source src) {
        var actor = access.require(FieldAccess.EXECUTE);
        if (!src.user().equals(actor.userId())
                || !src.row().personId().equals(actor.personId())
                || !src.row().deviceId().equals(actor.deviceId())) throw denied();
    }

    @EventListener
    public void found(RecordFound event) {
        if (processed(event.recordId())) return;
        store.serialize(event.equipmentId());
        if (processed(event.recordId())) return;
        var r = original(event.recordId(), event.recordAt());
        // PostgreSQL 回读 timestamptz 时可能规范为 UTC，比较同一瞬间，不比较终端偏移。
        if (r.level() == ResultLevel.NORMAL
                || !r.recordAt().isEqual(event.recordAt())
                || !event.equals(
                        new RecordFound(
                                r.id(),
                                event.recordAt(),
                                r.taskId(),
                                r.opId(),
                                r.equipmentId(),
                                r.checkItemId(),
                                r.pointCode(),
                                r.level()))) throw missing();
        var src = source(r);
        requireOrigin(src);
        raise(src, null);
        if (r.itemType() == CheckType.MEASURE && !r.timeSuspect()) following(src);
    }

    @EventListener
    public void measured(MeasurementSaved event) {
        var r = original(event.recordId(), event.recordAt());
        if (r.level() != ResultLevel.NORMAL || r.itemType() != CheckType.MEASURE || r.timeSuspect())
            return;
        store.serialize(r.equipmentId());
        var src = source(r);
        requireOrigin(src);
        evaluate(src);
        following(src);
    }

    private int rises(CheckDefinition d) {
        int count =
                d.trendRiseCount() == null
                        ? params.requiredInteger("inspection.trend.rise-count")
                        : d.trendRiseCount();
        if (count <= 0) throw bad();
        return count;
    }

    private static boolean sameSeries(Source current, Source other) {
        return current.item().equals(other.item())
                && TaskMaterial.reference(current.machine())
                        .equals(TaskMaterial.reference(other.machine()));
    }

    // 已到记录中插入一笔迟传时，最多影响后面 N 项。已生成的历史异常不自动撤销。
    private void following(Source src) {
        var r = src.row();
        var next =
                store.db.query(
                        """
                select * from inspection.record where equipment_id=? and check_item_id=?
                  and point_code is not distinct from cast(? as varchar) and record_at>?
                order by record_at,id limit ?
                """,
                        InspectionRecords::mapReading,
                        r.equipmentId(),
                        r.checkItemId(),
                        r.pointCode(),
                        r.recordAt(),
                        rises(src.item().item()));
        for (var other : next) {
            if (other.timeSuspect() || other.taskId() == null || !tasks.visible(other.taskId()))
                break;
            var candidate = source(other);
            if (!sameSeries(src, candidate)) break;
            if (other.level() == ResultLevel.NORMAL) evaluate(candidate);
        }
    }

    private boolean gap(InspectionReading r, OffsetDateTime prior) {
        return Boolean.TRUE.equals(
                store.db.queryForObject(
                        """
                select exists(select 1 from inspection.task t join inspection.assessment a on a.task_id=t.id
                    cross join lateral jsonb_array_elements(a.missed_items) as m
                    where t.window_end>? and t.window_end<=? and m->>'equipmentId'=? and m->>'checkItemId'=?
                      and m->>'pointCode' is not distinct from cast(? as text)
                      and not exists(select 1 from inspection.record_key k where k.task_id=t.id
                        and k.equipment_id=? and k.check_item_id=? and k.point_code is not distinct from cast(? as varchar)))
                """,
                        Boolean.class,
                        prior,
                        r.recordAt(),
                        r.equipmentId().toString(),
                        r.checkItemId().toString(),
                        r.pointCode(),
                        r.equipmentId(),
                        r.checkItemId(),
                        r.pointCode()));
    }

    private void evaluate(Source src) {
        var r = src.row();
        if (processed(r.id())) return;
        var d = src.item().item();
        int n = rises(d);
        var samples = new ArrayList<AnomalyRules.Sample>();
        var keys = new ArrayList<UUID>();
        samples.add(new AnomalyRules.Sample(r.recordAt(), r.valueNum()));
        keys.add(r.id());
        var prior =
                store.db.query(
                        """
                select * from inspection.record where equipment_id=? and check_item_id=?
                  and point_code is not distinct from cast(? as varchar) and record_at<=? and id<>?
                order by record_at desc,id desc limit ?
                """,
                        InspectionRecords::mapReading,
                        r.equipmentId(),
                        r.checkItemId(),
                        r.pointCode(),
                        r.recordAt(),
                        r.id(),
                        n);
        for (var p : prior) {
            if (p.timeSuspect()
                    || p.valueNum() == null
                    || p.taskId() == null
                    || !p.recordAt().isBefore(samples.getLast().time())
                    || !tasks.visible(p.taskId())
                    || !sameSeries(src, source(p))) break;
            samples.add(new AnomalyRules.Sample(p.recordAt(), p.valueNum()));
            keys.add(p.id());
        }
        String reason = AnomalyRules.trend(samples, n, d.trendRatePct());
        if (reason == null) return;
        int used = "RATE".equals(reason) ? 2 : samples.size();
        if (gap(r, samples.get(used - 1).time())) return;
        raise(
                src,
                new TrendEvidence(reason, n, d.trendRatePct(), List.copyOf(keys.subList(0, used))));
    }

    private void raise(Source src, TrendEvidence trend) {
        var r = src.row();
        var m = src.machine();
        var target =
                new Target(
                        r.equipmentId(),
                        m.locationId(),
                        r.unitId(),
                        m.machine().ownerOrgId(),
                        m.specialtyCode(),
                        m.domainCode());
        var origin =
                new Origin(
                        src.user(),
                        r.personId(),
                        r.deviceId(),
                        r.opId(),
                        r.recordAt(),
                        r.receivedAt(),
                        r.timeSuspect());
        String value =
                r.valueNum() != null
                        ? r.valueNum().toPlainString()
                        : Objects.toString(r.valueInt(), r.observeResult());
        String source =
                trend != null
                        ? "TREND"
                        : r.layer() == Layer.CARE || r.layer() == Layer.CARE_JOINT
                                ? "CARE"
                                : "INSPECTION";
        String criticality =
                access.permissions.has(access.actor().userId(), "asset:equipment:view")
                        ? access.equipment.get(r.equipmentId()).criticality()
                        : null;
        var finding =
                new Finding(
                        target,
                        m.machine().classId(),
                        criticality,
                        src.item(),
                        r.pointCode(),
                        trend == null ? Severity.valueOf(r.level().name()) : Severity.WARN,
                        source,
                        r.source(),
                        r.phenomenonCode(),
                        r.valueText(),
                        value,
                        r.photoIds(),
                        origin,
                        r.id(),
                        r.taskId(),
                        r.level(),
                        trend);
        intake.accept(intake.prepare(finding));
    }
}
