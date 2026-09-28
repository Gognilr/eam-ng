package com.plant.eam.common.imports;

import java.util.List;

/** Result of validating one row without writing business data. */
public record RowResult(List<ImportFieldError> errors) {

    public RowResult {
        errors = List.copyOf(errors);
    }

    public boolean valid() {
        return errors.isEmpty();
    }
}
