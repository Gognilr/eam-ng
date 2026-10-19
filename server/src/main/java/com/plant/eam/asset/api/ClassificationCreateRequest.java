package com.plant.eam.asset.api;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.*;
import java.util.UUID;

@Schema(additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
public record ClassificationCreateRequest(
        @NotBlank @Size(max = 100) String name,
        @NotNull Integer sort,
        UUID parentId,
        @Size(max = 32) String domainCode,
        @Size(max = 32) String specialtyCode) {
    @JsonAnySetter
    public void rejectUnsupportedField(String field, Object value) {
        throw new IllegalArgumentException("分类创建请求含未支持字段");
    }
}
