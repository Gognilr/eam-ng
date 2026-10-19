package com.plant.eam.asset.api;

import jakarta.validation.constraints.*;
import java.util.UUID;

public record PositionGroupRequest(
        @NotBlank @Size(max = 40) String code,
        @NotBlank @Size(max = 100) String name,
        UUID unitId,
        @Min(1) Integer maxParallelMaint,
        @Size(max = 200) String remark,
        @Min(0) Integer version) {}
