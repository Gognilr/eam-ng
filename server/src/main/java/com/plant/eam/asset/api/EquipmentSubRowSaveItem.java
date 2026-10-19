package com.plant.eam.asset.api;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.media.SchemaProperty;
import jakarta.validation.constraints.NotNull;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

@Schema(
        additionalProperties = Schema.AdditionalPropertiesValue.FALSE,
        requiredProperties = {"data"})
@SchemaProperty(
        name = "data",
        schema =
                @Schema(
                        types = {"object"},
                        requiredMode = Schema.RequiredMode.REQUIRED,
                        additionalProperties = Schema.AdditionalPropertiesValue.TRUE))
public record EquipmentSubRowSaveItem(
        @Schema(
                        types = {"string", "null"},
                        format = "uuid",
                        description = "当前修订的原行id；省略表示新行，不接受客户端旧值证明")
                UUID sourceRowId,
        @NotNull @Schema(hidden = true) JsonNode data) {
    public EquipmentSubRowSaveItem {
        data = data == null ? null : data.deepCopy();
    }

    @Override
    @Schema(hidden = true)
    public JsonNode data() {
        return data == null ? null : data.deepCopy();
    }

    @JsonAnySetter
    public void rejectUnsupportedField(String field, Object value) {
        throw new IllegalArgumentException("设备子表行含未支持字段");
    }
}
