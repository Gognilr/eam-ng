package com.plant.eam.approval.api;

import java.time.OffsetDateTime;
import java.util.UUID;

public record ApprovalTaskView(
        UUID id,
        UUID instanceId,
        String docType,
        UUID docId,
        String docTitle,
        String nodeName,
        OffsetDateTime createdAt,
        long version) {}
