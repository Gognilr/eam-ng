package com.plant.eam.config.spi;

import java.util.Map;
import java.util.UUID;

public record ConfigAuditEntry(
        String action,
        String docType,
        UUID docId,
        UUID operatorId,
        String operatorName,
        String summary,
        Map<String, Object> detail) {}
