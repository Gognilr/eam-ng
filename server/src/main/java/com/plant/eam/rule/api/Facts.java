package com.plant.eam.rule.api;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

public record Facts(Map<String, Object> values) {
    public Facts {
        values = Collections.unmodifiableMap(new LinkedHashMap<>(values));
    }
}
