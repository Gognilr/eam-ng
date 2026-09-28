package com.plant.eam.attr.spi;

import java.util.Map;
import java.util.UUID;

public record AttrAuditEntry(
        String action,
        String docType,
        UUID docId,
        UUID operatorId,
        String operatorName,
        String summary,
        Map<String, Object> detail) {
    public AttrAuditEntry {
        detail = Map.copyOf(detail);
    }
}
