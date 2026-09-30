package com.plant.eam.audit.api;

import java.time.OffsetDateTime;
import java.util.UUID;

public record AuditLogFilter(
        OffsetDateTime from,
        OffsetDateTime to,
        String category,
        String moduleCode,
        String action,
        String docType,
        UUID docId,
        UUID operatorId) {}
