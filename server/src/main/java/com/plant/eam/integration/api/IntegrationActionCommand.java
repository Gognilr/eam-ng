package com.plant.eam.integration.api;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import tools.jackson.databind.JsonNode;

public record IntegrationActionCommand(
        @Size(max = 500) String reason,
        JsonNode payload,
        @NotNull @PositiveOrZero Integer version) {}
