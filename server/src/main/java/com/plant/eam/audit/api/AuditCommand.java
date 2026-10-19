package com.plant.eam.audit.api;

import java.util.UUID;

public record AuditCommand(
        String category,
        String action,
        String moduleCode,
        String docType,
        UUID docId,
        UUID operatorId,
        String operatorName,
        String summary,
        Object detail) {}
