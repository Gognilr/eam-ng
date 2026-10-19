package com.plant.eam.asset.api;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.media.SchemaProperty;
import jakarta.validation.constraints.*;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

@Schema(additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
@SchemaProperty(
        name = "commonAttrs",
        schema =
                @Schema(
                        types = {"object", "null"},
                        additionalProperties = Schema.AdditionalPropertiesValue.TRUE))
public record ModelCreateRequest(
        @NotNull UUID manufacturerId,
        @NotBlank @Size(max = 100) String modelNo,
        @NotNull UUID classId,
        @Schema(hidden = true) JsonNode commonAttrs,
        UUID attrVersionId,
        @Size(max = 300) String remark) {
    public ModelCreateRequest {
        commonAttrs = commonAttrs == null ? null : commonAttrs.deepCopy();
    }

    @Override
    @Schema(hidden = true)
    public JsonNode commonAttrs() {
        return commonAttrs == null ? null : commonAttrs.deepCopy();
    }

    @JsonAnySetter
    public void rejectUnsupportedField(String field, Object value) {
        throw new IllegalArgumentException("型号新增请求含未支持字段");
    }
}
