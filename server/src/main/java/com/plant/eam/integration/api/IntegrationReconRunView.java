package com.plant.eam.integration.api;

import java.time.OffsetDateTime;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

public record IntegrationReconRunView(
        UUID id,
        String integrationCode,
        OffsetDateTime runAt,
        String status,
        int diffCount,
        JsonNode differences,
        OffsetDateTime resolvedAt,
        UUID resolvedBy,
        int version) {}
