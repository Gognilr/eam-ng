package com.plant.eam.asset.api;

import jakarta.validation.constraints.*;
import java.util.UUID;

public record LocationCreateRequest(
        @NotBlank @Size(max = 20) String code,
        @NotBlank String nodeType,
        UUID parentId,
        UUID ownerOrgId,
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
