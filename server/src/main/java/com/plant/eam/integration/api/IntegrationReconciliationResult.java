package com.plant.eam.integration.api;

import java.util.List;
import tools.jackson.databind.JsonNode;

public record IntegrationReconciliationResult(List<JsonNode> differences, JsonNode summary) {
    public IntegrationReconciliationResult {
        differences = List.copyOf(differences);
    }
}
