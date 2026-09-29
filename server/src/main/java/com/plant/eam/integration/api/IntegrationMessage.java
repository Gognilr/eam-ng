package com.plant.eam.integration.api;

import java.time.OffsetDateTime;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

public record IntegrationMessage(
        UUID id,
        String integrationCode,
        String messageType,
        String businessKey,
        JsonNode payload,
        String docType,
        UUID docId,
        int attempts,
        OffsetDateTime createdAt) {}
