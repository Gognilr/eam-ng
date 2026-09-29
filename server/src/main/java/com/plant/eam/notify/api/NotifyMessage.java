package com.plant.eam.notify.api;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

public record NotifyMessage(
        UUID id,
        String eventCode,
        String category,
        String title,
        String body,
        String docType,
        UUID docId,
        OffsetDateTime createdAt,
        OffsetDateTime readAt,
        int mergedCount,
        boolean ackRequired,
        OffsetDateTime ackedAt,
        OffsetDateTime handledAt,
        List<NotifyDocumentRef> documents,
        List<String> availableActions) {
    public NotifyMessage {
        documents = documents == null ? List.of() : List.copyOf(documents);
        availableActions = availableActions == null ? List.of() : List.copyOf(availableActions);
    }
}
