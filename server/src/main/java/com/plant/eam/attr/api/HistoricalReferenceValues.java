package com.plant.eam.attr.api;

import java.util.*;
import tools.jackson.databind.JsonNode;

public record HistoricalReferenceValues(
        UUID versionId, String scope, String scopeCode, Map<String, Map<String, JsonNode>> values) {
    public HistoricalReferenceValues {
        values = copy(values);
    }

    @Override
    public Map<String, Map<String, JsonNode>> values() {
        return copy(values);
    }

    private static Map<String, Map<String, JsonNode>> copy(
            Map<String, Map<String, JsonNode>> source) {
        var result = new TreeMap<String, Map<String, JsonNode>>();
        source.forEach(
                (type, fields) -> {
                    var copied = new TreeMap<String, JsonNode>();
                    fields.forEach((code, value) -> copied.put(code, value.deepCopy()));
                    result.put(type, Collections.unmodifiableMap(copied));
                });
        return Collections.unmodifiableMap(result);
    }
}
