package com.plant.eam.approval.api;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

public record ApprovalTaskView(
        UUID id,
        UUID instanceId,
        String docType,
        UUID docId,
        String docTitle,
        String nodeName,
        OffsetDateTime createdAt,
        long version,
        String status,
        OffsetDateTime dueAt,
        OffsetDateTime doneAt,
        UUID delegatedFromUserId,
        String delegatedFromUserName,
        List<String> availableActions) {
    public ApprovalTaskView {
        availableActions = availableActions == null ? List.of() : List.copyOf(availableActions);
    }
}
