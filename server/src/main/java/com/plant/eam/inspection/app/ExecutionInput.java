package com.plant.eam.inspection.app;

import static com.plant.eam.inspection.app.InspectionAccess.*;
import static com.plant.eam.inspection.domain.ExecutionRules.*;

import com.plant.eam.asset.api.RunEventType;
import com.plant.eam.common.module.SyncOperationHandler.Operation;
import com.plant.eam.inspection.api.InspectionModel.UseState;
import java.util.*;
import tools.jackson.databind.JsonNode;

/** P4 外层已固定时间、操作号和终端。业务载荷不允许携带替代时刻、身份、级别或统计。 */
record ExecutionInput(
        int planVersion,
        int seq,
        UUID point,
        String uid,
        String reason,
        List<Photo> photos,
        Map<UUID, Machine> machines) {
    static final String START = "insp.task.start",
            TAG = "insp.point.checkin",
            DAMAGE = "insp.nfc.abnormal",
            SUBMIT = "insp.record.submit",
            FINISH = "insp.task.complete";

    record Run(RunEventType type, int version) {}

    record Value(Reading row, boolean batch) {}

    record Machine(UUID id, UseState state, Run run, List<Value> readings) {}

    private static void only(JsonNode source, String... keys) {
        if (source == null
                || !source.isObject()
                || !Set.of(keys).containsAll(source.propertyNames())) throw bad();
    }

    private static String text(JsonNode p, String k) {
        if (!p.hasNonNull(k)) return null;
        if (!p.get(k).isTextual() || p.get(k).asString().isBlank()) throw bad();
        return p.get(k).asString();
    }

    private static String required(JsonNode p, String k) {
        String v = text(p, k);
        if (v == null) throw bad();
        return v;
    }

    private static int number(JsonNode p, String k) {
        var v = p.path(k);
        if (!v.isIntegralNumber() || !v.canConvertToInt() || v.intValue() < 0) throw bad();
        return v.intValue();
    }

    private static UUID id(JsonNode p, String key) {
        var raw = required(p, key);
        var id = UUID.fromString(raw);
        if (!raw.equalsIgnoreCase(id.toString())) throw bad();
        return id;
    }

    private static List<Photo> photos(JsonNode p) {
        if (!p.has("photos")) return List.of();
        if (!p.get("photos").isArray()) throw bad();
        var result = new ArrayList<Photo>();
        for (var v : p.get("photos")) {
            only(v, "fileId", "sha256");
            String sha = required(v, "sha256").toLowerCase(Locale.ROOT);
            if (!sha.matches("[0-9a-f]{64}")) throw bad();
            result.add(new Photo(id(v, "fileId"), sha));
        }
        return List.copyOf(result);
    }

    private static Machine machine(JsonNode p) {
        only(p, "equipmentId", "state", "runEvent", "readings", "normalObservations");
        Run run = null;
        if (p.hasNonNull("runEvent")) {
            var v = p.get("runEvent");
            only(v, "type", "version", "confirmed");
            if (!v.path("confirmed").isBoolean() || !v.get("confirmed").asBoolean()) throw bad();
            run = new Run(RunEventType.valueOf(required(v, "type")), number(v, "version"));
        }
        var readings = new ArrayList<Value>();
        for (var field : List.of("readings", "normalObservations")) {
            boolean batch = field.equals("normalObservations");
            if (batch && !p.has(field)) continue;
            if (!p.path(field).isArray()) throw bad();
            for (var v : p.get(field)) {
                if (batch) only(v, "id", "checkItemId", "pointCode", "photos");
                else
                    only(
                            v,
                            "id",
                            "checkItemId",
                            "pointCode",
                            "observeResult",
                            "phenomenonCode",
                            "valueNum",
                            "valueInt",
                            "valueText",
                            "photos");
                if (v.hasNonNull("valueNum") && !v.get("valueNum").isNumber()) throw bad();
                readings.add(
                        new Value(
                                new Reading(
                                        id(v, "id"),
                                        id(v, "checkItemId"),
                                        text(v, "pointCode"),
                                        batch ? "NORMAL" : text(v, "observeResult"),
                                        text(v, "phenomenonCode"),
                                        v.hasNonNull("valueNum")
                                                ? v.get("valueNum").decimalValue()
                                                : null,
                                        v.hasNonNull("valueInt") ? number(v, "valueInt") : null,
                                        text(v, "valueText"),
                                        photos(v)),
                                batch));
            }
        }
        return new Machine(
                id(p, "equipmentId"),
                UseState.valueOf(required(p, "state")),
                run,
                List.copyOf(readings));
    }

    static ExecutionInput parse(String code, Operation op) {
        if (op == null
                || !code.equals(op.operationCode())
                || op.entityId() == null
                || op.opId() == null
                || op.deviceTime() == null
                || op.payload() == null) throw bad();
        try {
            var p = op.payload();
            var machines = new LinkedHashMap<UUID, Machine>();
            var all = new ArrayList<Photo>();
            switch (code) {
                case START, FINISH -> only(p, "planVersion");
                case TAG -> {
                    only(p, "planVersion", "seq", "taskPointId", "nfcUid");
                    required(p, "nfcUid");
                    id(p, "taskPointId");
                }
                case DAMAGE -> {
                    only(p, "planVersion", "seq", "taskPointId", "reason", "photos");
                    id(p, "taskPointId");
                    required(p, "reason");
                    all.addAll(photos(p));
                }
                case SUBMIT -> {
                    only(p, "planVersion", "seq", "taskPointId", "machines");
                    if (!p.path("machines").isArray() || p.get("machines").isEmpty()) throw bad();
                    var keys = new HashSet<UUID>();
                    for (var v : p.get("machines")) {
                        var machine = machine(v);
                        if (machines.put(machine.id(), machine) != null) throw bad();
                        for (var value : machine.readings()) {
                            if (!keys.add(value.row().id())) throw bad();
                            all.addAll(value.row().photos());
                        }
                    }
                }
                default -> throw bad();
            }
            int seq = START.equals(code) || FINISH.equals(code) ? 0 : number(p, "seq");
            if (seq == 0 && p.has("seq")) throw bad();
            var fileIds = new HashSet<>(op.fileIds());
            if (all.size() != op.fileIds().size()
                    || fileIds.size() != all.size()
                    || !fileIds.equals(new HashSet<>(all.stream().map(Photo::fileId).toList())))
                throw bad();
            return new ExecutionInput(
                    number(p, "planVersion"),
                    seq,
                    p.hasNonNull("taskPointId") ? id(p, "taskPointId") : null,
                    TAG.equals(code) ? required(p, "nfcUid").toUpperCase(Locale.ROOT) : null,
                    text(p, "reason"),
                    List.copyOf(all),
                    Map.copyOf(machines));
        } catch (IllegalArgumentException | ArithmeticException invalid) {
            throw bad();
        }
    }
}
