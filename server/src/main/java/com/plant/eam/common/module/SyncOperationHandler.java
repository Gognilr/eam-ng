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
