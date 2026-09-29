package com.plant.eam.integration.api;

import java.time.OffsetDateTime;
import tools.jackson.databind.JsonNode;

public record IntegrationConfigView(
        String code,
        String name,
        String ownerModule,
        boolean enabled,
        String mode,
        JsonNode params,
        boolean hasSecrets,
        String status,
        int consecutiveFailures,
        OffsetDateTime lastSuccessAt,
        OffsetDateTime lastFailureAt,
        OffsetDateTime lastTestAt,
        String lastTestResult,
        int version) {}
