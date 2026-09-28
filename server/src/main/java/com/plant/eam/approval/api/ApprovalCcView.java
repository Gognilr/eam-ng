package com.plant.eam.approval.api;

import java.time.OffsetDateTime;
import java.util.UUID;

public record ApprovalCcView(
        UUID id,
        UUID instanceId,
        String docType,
        UUID docId,
        String docTitle,
        OffsetDateTime createdAt,
        OffsetDateTime readAt) {}
