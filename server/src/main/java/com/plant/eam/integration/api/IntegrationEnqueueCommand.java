package com.plant.eam.integration.api;

import java.util.UUID;
import tools.jackson.databind.JsonNode;

public record IntegrationEnqueueCommand(
        String integrationCode,
        String messageType,
        String businessKey,
        JsonNode payload,
        String docType,
        UUID docId) {}
