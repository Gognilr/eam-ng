package com.plant.eam.asset.api;

import com.plant.eam.lifecycle.api.ActionInfo;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.media.SchemaProperty;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

@SchemaProperty(
        name = "commonAttrs",
        schema =
                @Schema(
                        types = {"object", "null"},
                        additionalProperties = Schema.AdditionalPropertiesValue.TRUE))
public record ModelView(
        UUID id,
        UUID manufacturerId,
        String modelNo,
        UUID classId,
        @Schema(hidden = true) JsonNode commonAttrs,
        UUID attrVersionId,
        String remark,
        boolean enabled,
        int version,
        OffsetDateTime createdAt,
        UUID createdBy,
        OffsetDateTime updatedAt,
        UUID updatedBy,
        List<ActionInfo> availableActions) {
    public ModelView {
        commonAttrs = commonAttrs == null ? null : commonAttrs.deepCopy();
        availableActions = List.copyOf(availableActions);
    }

    @Override
    @Schema(hidden = true)
    public JsonNode commonAttrs() {
        return commonAttrs == null ? null : commonAttrs.deepCopy();
    }
}
