package com.plant.eam.rule.api;

import java.util.Map;

public record Facts(Map<String, Object> values) {
    public Facts {
        values = Map.copyOf(values);
    }
}
