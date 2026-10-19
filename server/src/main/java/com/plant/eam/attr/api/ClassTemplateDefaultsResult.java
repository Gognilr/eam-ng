package com.plant.eam.attr.api;

import java.util.UUID;
import tools.jackson.databind.JsonNode;

public record ClassTemplateDefaultsResult(
        UUID templateVersionId, JsonNode values, ValidationResult validation) {
    public ClassTemplateDefaultsResult {
        values = values == null ? null : values.deepCopy();
    }

    @Override
    public JsonNode values() {
        return values == null ? null : values.deepCopy();
    }
}
