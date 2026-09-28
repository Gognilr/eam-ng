package com.plant.eam.approval.api;

import java.time.OffsetDateTime;
import java.util.UUID;

public record ApprovalTaskOverdue(
        UUID taskId,
        UUID instanceId,
        String docType,
        UUID docId,
        UUID assigneeUserId,
        OffsetDateTime dueAt) {
    public static final String TYPE = "approval.task.overdue";
}
