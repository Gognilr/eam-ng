package com.plant.eam.asset.api;

import io.swagger.v3.oas.annotations.media.Schema;

public record EquipmentEventVoidRequest(
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, minimum = "0") Integer version,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, minLength = 1, maxLength = 300)
                String reason) {}
