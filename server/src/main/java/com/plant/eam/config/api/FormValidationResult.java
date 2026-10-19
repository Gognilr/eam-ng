package com.plant.eam.config.api;

import java.util.Map;

public record FormValidationResult(boolean valid, Map<String, String> fieldErrors) {
    public FormValidationResult {
        fieldErrors = Map.copyOf(fieldErrors);
    }
}
