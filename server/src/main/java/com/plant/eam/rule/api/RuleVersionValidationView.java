package com.plant.eam.rule.api;

import java.util.List;

public record RuleVersionValidationView(boolean valid, List<String> issues) {
    public RuleVersionValidationView {
        issues = List.copyOf(issues);
    }
}
