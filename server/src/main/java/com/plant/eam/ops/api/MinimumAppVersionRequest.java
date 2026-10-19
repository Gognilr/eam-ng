package com.plant.eam.ops.api;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record MinimumAppVersionRequest(
        @NotNull Integer version,
        @NotNull @Size(max = 64) @Pattern(regexp = "[0-9]+\\.[0-9]+\\.[0-9]+")
                String minimumAppVersion) {}
