package com.plant.eam.asset.api;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.*;

@Schema(additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
public record ManufacturerUpdateRequest(
        @NotNull @Min(0) Integer version,
        @NotBlank @Size(max = 200) String name,
        @Size(max = 50) String shortName,
        @Size(max = 50) String country,
        @Size(max = 300) String contact,
        @Size(max = 300) String remark) {
    @JsonAnySetter
    public void rejectUnsupportedField(String field, Object value) {
        throw new IllegalArgumentException("制造商维护请求含未支持字段");
    }
}
