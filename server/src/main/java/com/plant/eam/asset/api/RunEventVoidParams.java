package com.plant.eam.asset.api;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.*;
import java.util.UUID;

@Schema(additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
public record RunEventVoidParams(
        @NotNull @Schema(requiredMode = Schema.RequiredMode.REQUIRED) UUID equipmentId,
        @NotNull @PositiveOrZero @Schema(requiredMode = Schema.RequiredMode.REQUIRED, minimum = "0")
                Integer equipmentVersion,
        @NotNull @PositiveOrZero @Schema(requiredMode = Schema.RequiredMode.REQUIRED, minimum = "0")
                Integer version,
        @NotBlank @Size(min = 1, max = 200) @Schema(requiredMode = Schema.RequiredMode.REQUIRED)
                String reason) {
    @JsonAnySetter
    public void rejectUnknown(String name, Object value) {
        throw new IllegalArgumentException("启停作废含未支持字段");
    }
}
