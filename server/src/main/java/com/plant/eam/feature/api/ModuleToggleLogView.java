package com.plant.eam.feature.api;

import java.time.OffsetDateTime;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

public record ModuleToggleLogView(
        UUID id,
        String moduleCode,
        String action,
        String reason,
        JsonNode impact,
        UUID operatorId,
        OffsetDateTime occurredAt) {}
