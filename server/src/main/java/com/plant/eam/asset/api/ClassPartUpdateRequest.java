package com.plant.eam.asset.api;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

@Schema(additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
public record ClassPartUpdateRequest(
        @NotNull @Min(0) Integer version,
        @NotBlank @Size(max = 100) String name,
        @NotNull Integer sort) {
    @JsonAnySetter
    public void rejectUnsupportedField(String field, Object value) {
        throw new IllegalArgumentException("部位修改请求含未支持字段");
    }
}
