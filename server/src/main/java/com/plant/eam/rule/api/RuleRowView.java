package com.plant.eam.rule.api;

import java.util.Map;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

public record RuleRowView(
        UUID id,
        int sequence,
        String name,
        JsonNode condition,
        Map<String, Object> outputs,
        boolean enabled,
        String remark) {
    public RuleRowView {
        outputs = Map.copyOf(outputs);
    }
}
