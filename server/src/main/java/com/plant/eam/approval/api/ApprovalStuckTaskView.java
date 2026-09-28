package com.plant.eam.approval.api;

import java.time.OffsetDateTime;
import java.util.UUID;

public record ApprovalStuckTaskView(
        UUID taskId,
        long version,
        UUID instanceId,
        String docType,
        UUID docId,
        String docTitle,
        String nodeName,
        UUID assigneeUserId,
        String reason,
        OffsetDateTime dueAt,
        OffsetDateTime createdAt) {}
