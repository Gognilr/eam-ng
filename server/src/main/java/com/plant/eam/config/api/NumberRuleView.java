package com.plant.eam.config.api;

import java.util.List;
import java.util.Map;

public record NumberRuleView(
        String code,
        String name,
        List<Map<String, Object>> segments,
        String sample,
        boolean enabled,
        long version) {
    public NumberRuleView {
        segments = List.copyOf(segments);
    }
}
