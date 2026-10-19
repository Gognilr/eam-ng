package com.plant.eam.attr.spi;

import java.util.*;
import tools.jackson.databind.JsonNode;

/** Q-492：服务端捕获的引用校验上下文；不是HTTP输入，也不代表已通过目标归属校验。 */
public record AttrDefaultReferenceContext(
        UUID actorId,
        UUID classId,
        UUID templateVersionId,
        String fieldType,
        Map<String, JsonNode> values,
        UUID modelId,
        Map<String, JsonNode> retainedValues) {
    public AttrDefaultReferenceContext {
        values = copy(values);
        retainedValues = copy(retainedValues);
    }

    public AttrDefaultReferenceContext(
            UUID actorId,
            UUID classId,
            UUID templateVersionId,
            String fieldType,
            Map<String, JsonNode> values) {
        this(actorId, classId, templateVersionId, fieldType, values, null, Map.of());
    }

    @Override
    public Map<String, JsonNode> retainedValues() {
        return copy(retainedValues);
    }

    @Override
    public Map<String, JsonNode> values() {
        return copy(values);
    }

    private static Map<String, JsonNode> copy(Map<String, JsonNode> input) {
        var result = new TreeMap<String, JsonNode>();
        if (input != null)
            input.forEach((key, value) -> result.put(key, value == null ? null : value.deepCopy()));
        return Collections.unmodifiableMap(result);
    }
}
