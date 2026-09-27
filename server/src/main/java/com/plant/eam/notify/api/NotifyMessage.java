package com.plant.eam.notify.api;

import java.time.OffsetDateTime;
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
        OffsetDateTime readAt) {}
