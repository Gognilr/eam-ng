package com.plant.eam.integration.api;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import tools.jackson.databind.JsonNode;

public record IntegrationConfigCommand(
        @NotNull Boolean enabled,
        @Size(max = 20) String mode,
        JsonNode params,
        JsonNode secrets,
        @NotNull @PositiveOrZero Integer version) {}
