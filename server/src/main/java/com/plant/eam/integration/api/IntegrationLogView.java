package com.plant.eam.integration.api;

import java.time.OffsetDateTime;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

public record IntegrationLogView(
        UUID id,
        OffsetDateTime loggedAt,
        String integrationCode,
        String direction,
        String operation,
        UUID outboxId,
        JsonNode requestSummary,
        JsonNode responseSummary,
        Integer httpStatus,
        Integer durationMs,
        boolean success,
        String error) {}
