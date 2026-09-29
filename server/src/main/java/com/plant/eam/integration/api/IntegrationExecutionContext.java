package com.plant.eam.integration.api;

import tools.jackson.databind.JsonNode;

/** Internal adapter context. Secret values must never be returned from a web endpoint or logged. */
public record IntegrationExecutionContext(
        String integrationCode,
        boolean enabled,
        String mode,
        JsonNode parameters,
        JsonNode secrets) {}
