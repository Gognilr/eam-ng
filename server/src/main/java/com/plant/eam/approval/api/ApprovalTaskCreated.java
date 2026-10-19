package com.plant.eam.approval.api;

import java.time.OffsetDateTime;
import java.util.UUID;

public record ApprovalTaskCreated(
        UUID taskId,
        UUID instanceId,
        String docType,
        UUID docId,
        UUID assigneeUserId,
        OffsetDateTime dueAt) {
    public static final String TYPE = "approval.task.created";
}
