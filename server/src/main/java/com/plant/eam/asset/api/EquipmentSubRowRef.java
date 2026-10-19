package com.plant.eam.asset.api;

import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.media.SchemaProperty;
import java.time.OffsetDateTime;
import java.util.Objects;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

@SchemaProperty(
        name = "data",
        schema =
                @Schema(
                        types = {"object"},
                        additionalProperties = Schema.AdditionalPropertiesValue.TRUE))
public record EquipmentSubRowRef(
        UUID id,
        UUID equipmentId,
        String subtableCode,
        int rowNo,
        @Schema(hidden = true) JsonNode data,
        UUID attrVersionId,
        int version,
        OffsetDateTime createdAt,
        UUID createdBy,
        OffsetDateTime updatedAt,
        UUID updatedBy) {
    public EquipmentSubRowRef {
        data = Objects.requireNonNull(data).deepCopy();
    }

    @Override
    @Schema(hidden = true)
    public JsonNode data() {
        return data.deepCopy();
    }
}
