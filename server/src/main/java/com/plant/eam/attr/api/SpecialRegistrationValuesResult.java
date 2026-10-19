package com.plant.eam.attr.api;

import java.util.*;
import tools.jackson.databind.JsonNode;

/** 引用清单只描述模板中已校验形状的字段，不能代替真实目标授权。 */
public record SpecialRegistrationValuesResult(
        UUID templateVersionId,
        ValidationResult validation,
        JsonNode values,
        Map<String, Map<String, JsonNode>> referenceValues) {
    public SpecialRegistrationValuesResult {
        Objects.requireNonNull(templateVersionId);
        Objects.requireNonNull(validation);
        values = values == null ? null : values.deepCopy();
        referenceValues = copy(referenceValues);
    }

    @Override
    public JsonNode values() {
        return values == null ? null : values.deepCopy();
    }

    @Override
    public Map<String, Map<String, JsonNode>> referenceValues() {
        return copy(referenceValues);
    }

    private static Map<String, Map<String, JsonNode>> copy(
            Map<String, Map<String, JsonNode>> source) {
        var result = new TreeMap<String, Map<String, JsonNode>>();
        source.forEach(
                (type, fields) -> {
                    var data = new TreeMap<String, JsonNode>();
                    fields.forEach((code, value) -> data.put(code, value.deepCopy()));
                    result.put(type, Collections.unmodifiableMap(data));
                });
        return Collections.unmodifiableMap(result);
    }
}
