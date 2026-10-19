package com.plant.eam.audit.api;

import java.time.OffsetDateTime;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

/** 不可删除的字段变更历史。 */
public record ChangeHistoryView(
        UUID id,
        String entityType,
        UUID entityId,
        JsonNode diff,
        String source,
        String reason,
        UUID changedBy,
        OffsetDateTime changedAt) {}
