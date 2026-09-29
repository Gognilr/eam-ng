package com.plant.eam.integration.api;

import java.time.OffsetDateTime;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

public record IntegrationOutboxView(
        UUID id,
        String integrationCode,
        String messageType,
        String businessKey,
        JsonNode payload,
        String docType,
        UUID docId,
        String status,
        int attempts,
        OffsetDateTime nextAttemptAt,
        String lastError,
        OffsetDateTime sentAt,
        int version) {}
