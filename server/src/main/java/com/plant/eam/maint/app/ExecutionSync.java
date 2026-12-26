package com.plant.eam.maint.app;

import com.plant.eam.common.module.*;
import com.plant.eam.maint.app.WorkOrderService.*;
import jakarta.validation.Validator;
import java.util.*;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/** Q-646 原单版本和前置动作的归属均以服务器收到时为准。 */
record ExecutionSync(
        String action,
        String permission,
        WorkOrderService orders,
        WorkOrderReceiptStore store,
        ObjectMapper json,
        Validator validator)
        implements BusinessReceiptHandler {
    public String moduleCode() {
        return "maint";
    }

    public String operationCode() {
        return "maint.wo." + action;
    }

    public Set<String> allowedDeviceKinds() {
        return Set.of("EX_PAD", "EX_PHONE");
    }

    public ScopeDecision validateScope(SyncExecutionContext ctx, Operation op) {
        return new ScopeDecision(
                store.available(ctx, op, permission) && store.readable(op.entityId()), null, null);
    }

    public Set<UUID> prerequisiteOperationIds(Operation op) {
        return WorkOrderSync.prerequisites(op);
    }

    public boolean mayReview(UUID uid, UUID entity, UUID op) {
        return store.review(uid, operationCode(), entity, op);
    }

    public boolean proves(
            UUID uid,
            UUID entity,
            UUID op,
            UUID owner,
            UUID device,
            String digest,
            String finding) {
        return store.proves(
                uid, operationCode(), entity, op, owner, device, digest, finding, action);
    }

    public Decision applyBound(
            SyncExecutionContext ctx, Operation op, boolean suspect, String digest) {
        if (suspect
                || (!op.fileIds().isEmpty()
                        && (!action.equals("complete") || op.fileIds().size() != 1))
                || !(op.payload() instanceof ObjectNode node)
                || !validateScope(ctx, op).allowed()) return WorkOrderSync.rejected();
        var payload = node.deepCopy();
        if (payload.has("prerequisiteOpId")) {
            var previous = prerequisiteOperationIds(op);
            if (previous.size() != 1
                    || !store.sameOrder(op.entityId(), previous.iterator().next(), ctx))
                return WorkOrderSync.rejected();
            payload.remove("prerequisiteOpId");
        }
        var keys =
                switch (action) {
                    case "take" -> Set.of("version");
                    case "log" -> Set.of("version", "reason");
                    case "complete" -> Set.of("version", "record");
                    default -> Set.<String>of();
                };
        if (!keys.equals(payload.propertyNames())
                || !payload.path("version").isIntegralNumber()
                || !payload.path("version").canConvertToInt()) return WorkOrderSync.rejected();
        if (action.equals("log")
                && (!payload.path("reason").isTextual()
                        || payload.path("reason").asText().isBlank()))
            return WorkOrderSync.rejected();
        if (action.equals("complete")) {
            var facts = payload.path("record");
            if (!facts.isObject()
                    || !Set.of("part", "mode", "cause", "measure", "repairResult", "techStatus")
                            .equals(facts.propertyNames())
                    || facts.properties().stream().anyMatch(e -> !e.getValue().isTextual())
                    || !"FULL".equals(facts.path("repairResult").asText())
                    || !Set.of("GOOD", "DEFECTIVE", "BAD")
                            .contains(facts.path("techStatus").asText()))
                return WorkOrderSync.rejected();
        }
        WorkCommand command;
        try {
            command = json.treeToValue(payload, WorkCommand.class);
        } catch (tools.jackson.core.JacksonException | IllegalArgumentException ex) {
            return WorkOrderSync.rejected();
        }
        if (!validator.validate(command).isEmpty() || !store.lock(op.entityId()))
            return WorkOrderSync.rejected();
        var before = orders.get(op.entityId());
        if (command.version() != before.version() || !before.availableActions().contains(action))
            return WorkOrderSync.rejected();
        if (!op.fileIds().isEmpty()
                && !orders.matchesCompletionPhoto(before.id(), command, op.fileIds().getFirst()))
            return WorkOrderSync.rejected();
        var after = orders.act(before.id(), action, command);
        store.save(ctx, op, digest, after);
        return new Decision(Decision.Status.APPLIED, null, "已办理工单 " + after.docNo());
    }
}
