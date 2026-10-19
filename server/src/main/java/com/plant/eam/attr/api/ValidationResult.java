package com.plant.eam.attr.api;

import java.util.List;

public record ValidationResult(boolean valid, List<FieldValidationError> errors) {
    public ValidationResult {
        errors = List.copyOf(errors);
    }
}
