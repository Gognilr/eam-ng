package com.plant.eam.asset.api;

import jakarta.validation.constraints.*;
import java.util.UUID;

public record LocationUpdateRequest(
        @NotNull @Min(0) Integer version,
        @NotBlank @Size(max = 100) String name,
        @Size(max = 50) String tagNo,
        @Size(max = 20) String mainItemNo,
        @Size(max = 12) String relationType,
        UUID positionGroupId,
        @NotNull Boolean inspectionPoint,
        @NotBlank String tagSource,
        @Size(max = 300) String supplementBasis,
        @Size(max = 300) String description,
        @NotNull Integer sort) {}
