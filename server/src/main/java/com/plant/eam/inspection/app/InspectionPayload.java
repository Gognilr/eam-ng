package com.plant.eam.inspection.app;

import static com.plant.eam.inspection.api.InspectionModel.*;
import static com.plant.eam.inspection.api.PlanModel.*;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.plant.eam.common.module.SyncDatasetProvider.Row;
import com.plant.eam.common.security.UserPrincipal;
import com.plant.eam.inspection.api.ExecutionModel.LastReading;
import com.plant.eam.inspection.app.ExecutionStore.Task;
import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.OffsetDateTime;
import java.util.*;
import tools.jackson.databind.ObjectMapper;

/** 现场数据集共享任务号，不按路线号或检查项号覆盖其他任务冻结的旧版本。 */
final class InspectionPayload {
    private InspectionPayload() {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    private record Stop(
            int seq,
            UUID taskPointId,
            UUID checkpointId,
            Integer checkpointVersion,
            String code,
            String name,
            String status,
            boolean submitted,
            List<UUID> equipmentIds,
            List<String> availableActions,
            String nfcUid) {
        @Override
        public String toString() {
            return "巡检现场点位";
        }
    }

    private record Item(UUID id, int version, CheckDefinition item) {}

    private record Machine(
            UUID equipmentId,
            String equipCode,
            String name,
            String tagNo,
            String useStatus,
            int version,
            String skipReason,
            List<Item> items,
            List<UUID> applicableItemIds) {}

    private record Reading(
            UUID equipmentId,
            UUID checkItemId,
            String pointCode,
            BigDecimal valueNum,
            Integer valueInt,
            OffsetDateTime recordAt) {}

    static CheckOptions options(CheckOptions source, Collection<CheckItem> items) {
        var methods = new HashSet<String>();
        var units = new HashSet<String>();
        var phenomena = new HashSet<String>();
        boolean unrestricted = false;
        for (var row : items) {
            var item = row.item();
            if (item.methodCode() != null) methods.add(item.methodCode());
            if (item.unitCode() != null) units.add(item.unitCode());
            if (item.itemType() == CheckType.OBSERVE) {
                if (item.phenomena().isEmpty()) unrestricted = true;
                else item.phenomena().forEach(p -> phenomena.add(p.code()));
            }
        }
        return new CheckOptions(
                source.methods().stream().filter(o -> methods.contains(o.code())).toList(),
                source.units().stream().filter(o -> units.contains(o.code())).toList(),
                unrestricted
                        ? source.phenomena()
                        : source.phenomena().stream()
                                .filter(o -> phenomena.contains(o.code()))
                                .toList());
    }

    static Map<String, Object> summary(
            Task task, UUID plan, List<String> actions, boolean materials) {
        var fields = base(task);
        fields.put("planId", plan);
        fields.put("name", task.plan().name());
        fields.put("layer", task.plan().layer());
        fields.put("targetKind", task.plan().targetKind());
        fields.put("targetId", task.plan().targetId());
        fields.put("targetVersion", task.plan().targetVersion());
        fields.put("windowStart", task.start());
        fields.put("windowEnd", task.end());
        var shift = InspectionTasks.shift(task.start(), task.snapshot().shiftStarts());
        if (shift != null) {
            fields.put("shiftCode", shift.code());
            fields.put("shiftStart", shift.start());
            fields.put("shiftEnd", shift.end());
        }
        fields.put("status", task.status());
        fields.put("nfcRequired", task.plan().nfcRequired());
        fields.put("hasMaterials", materials);
        fields.put("availableActions", actions);
        return fields;
    }

    static Map<String, Object> route(Task task, UserPrincipal user, List<String> actions) {
        var target = task.snapshot().target();
        var stops = new ArrayList<Stop>();
        for (var s : target.stops()) {
            var point = task.points().get(s.seq());
            boolean submitted = task.submitted().contains(s.seq());
            boolean scan =
                    task.plan().nfcRequired() && !submitted && point != null && !point.visited();
            stops.add(
                    new Stop(
                            s.seq(),
                            point == null ? null : point.id(),
                            s.checkpointId(),
                            s.checkpointVersion(),
                            s.code(),
                            s.name(),
                            point == null ? null : point.status(),
                            submitted,
                            s.equipment().stream().map(e -> e.machine().equipmentId()).toList(),
                            InspectionExecution.stopActions(task, s.seq(), user, actions),
                            scan ? point.tag() : null));
        }
        var fields = base(task);
        fields.put("code", target.code());
        fields.put("name", target.name());
        fields.put("stops", List.copyOf(stops));
        return fields;
    }

    static Map<String, Object> checks(Task task, Collection<TaskEquipment> equipment) {
        var machines = new ArrayList<Machine>();
        var used = new ArrayList<CheckItem>();
        for (var ref : equipment) {
            var e = ref.machine();
            var items = task.items(e.equipmentId());
            used.addAll(items);
            var selected = InspectionSubmission.applicable(task, e.equipmentId(), e.useStatus());
            machines.add(
                    new Machine(
                            e.equipmentId(),
                            e.equipCode(),
                            e.name(),
                            e.tagNo(),
                            e.useStatus(),
                            e.version(),
                            "UNDER_REPAIR".equals(e.useStatus()) ? "UNDER_REPAIR" : null,
                            items.stream()
                                    .map(i -> new Item(i.id(), i.version(), i.item()))
                                    .toList(),
                            selected.keySet().stream()
                                    .map(InspectionSubmission.Key::item)
                                    .distinct()
                                    .toList()));
        }
        var fields = base(task);
        fields.put("machines", List.copyOf(machines));
        fields.put("options", options(task.snapshot().options(), used));
        return fields;
    }

    static Map<String, Object> readings(Task task, Map<UUID, List<LastReading>> byMachine) {
        var values = new ArrayList<Reading>();
        byMachine.forEach(
                (machine, readings) ->
                        readings.forEach(
                                v ->
                                        values.add(
                                                new Reading(
                                                        machine,
                                                        v.checkItemId(),
                                                        v.pointCode(),
                                                        v.valueNum(),
                                                        v.valueInt(),
                                                        v.recordAt()))));
        var fields = base(task);
        fields.put("readings", List.copyOf(values));
        return fields;
    }

    static Map<String, Object> base(Task task) {
        var fields = new LinkedHashMap<String, Object>();
        fields.put("taskId", task.id());
        fields.put("taskVersion", task.version());
        fields.put("planVersion", task.planVersion());
        return fields;
    }

    // 同一任务版本内，开窗、可办动作、实物状态或上次读数也会变化。仅对稳定顺序的实际下发字段取版本。
    static Row row(ObjectMapper json, UUID taskId, long sequence, Map<String, Object> fields) {
        try {
            byte[] digest =
                    MessageDigest.getInstance("SHA-256").digest(json.writeValueAsBytes(fields));
            return new Row(
                    taskId, ByteBuffer.wrap(digest).getLong() & Long.MAX_VALUE, sequence, fields);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("系统缺少同步摘要算法", impossible);
        }
    }
}
