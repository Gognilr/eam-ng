package com.plant.eam.integration.api;

import java.time.OffsetDateTime;
import tools.jackson.databind.JsonNode;

public record IntegrationTestView(
        String integrationCode, boolean success, OffsetDateTime testedAt, JsonNode summary) {}
