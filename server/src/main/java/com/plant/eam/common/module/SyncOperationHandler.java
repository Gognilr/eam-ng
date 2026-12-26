package com.plant.eam.common.module;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

/** Source-module capability for validating and applying one mobile business operation. */
public interface SyncOperationHandler {

    String moduleCode();

    String operationCode();

    Set<String> allowedDeviceKinds();

    ScopeDecision validateScope(SyncExecutionContext context, Operation operation);

    Decision apply(SyncExecutionContext context, Operation operation, boolean timeSuspect);

    /** 由业务处理方从已校验的操作中提取必须先成功的同人同端操作。 */
    default Set<UUID> prerequisiteOperationIds(Operation operation) {
        return Set.of();
    }

    /** Q-637 由业务模块按当前操作人和原对象复核核销范围。缺提供者不能核销。 */
    default boolean mayReview(UUID actorId, UUID entityId, UUID opId) {
        return false;
    }

    record Operation(
            UUID opId,
            long sequence,
            String operationCode,
            UUID entityId,
            JsonNode payload,
            List<UUID> fileIds,
            OffsetDateTime deviceTime) {
        public Operation {
            fileIds = List.copyOf(fileIds);
            payload = payload == null ? null : payload.deepCopy();
        }
    }

    record ScopeDecision(boolean allowed, String code, String message) {}

    record Decision(Status status, String code, String message) {
        public enum Status {
            APPLIED,
            REJECTED,
            RETRY
        }
    }
}
