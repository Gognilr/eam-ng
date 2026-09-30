package com.plant.eam.audit.api;

import java.time.OffsetDateTime;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

public record AuditLogView(
        UUID id,
        OffsetDateTime loggedAt,
        String category,
        String action,
        String moduleCode,
        String docType,
        UUID docId,
        UUID operatorId,
        String operatorName,
        UUID deviceId,
        String ip,
        String summary,
        JsonNode detail,
        String prevHash,
        String hash,
        OffsetDateTime sealedAt,
        int hashVersion) {}
