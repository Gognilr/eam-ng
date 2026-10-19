package com.plant.eam.approval.api;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

public record ApprovalHistoryItem(
        UUID id,
        UUID instanceId,
        UUID taskId,
        String nodeCode,
        String action,
        UUID operatorId,
        String operatorName,
        List<UUID> targetUserIds,
        String targetNodeCode,
        String opinion,
        OffsetDateTime occurredAt) {
    public ApprovalHistoryItem {
        targetUserIds = targetUserIds == null ? List.of() : List.copyOf(targetUserIds);
    }
}
