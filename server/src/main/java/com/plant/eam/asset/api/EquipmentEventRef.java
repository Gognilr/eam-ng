package com.plant.eam.asset.api;

import com.plant.eam.lifecycle.api.ActionInfo;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.media.SchemaProperty;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

@SchemaProperty(
        name = "attrs",
        schema =
                @Schema(
                        types = {"object", "null"},
                        additionalProperties = Schema.AdditionalPropertiesValue.TRUE))
public record EquipmentEventRef(
        UUID id,
        UUID equipmentId,
        UUID locationId,
        String eventType,
        String recordTypeCode,
        OffsetDateTime occurredAt,
        String title,
        String description,
        @Schema(hidden = true) JsonNode attrs,
        UUID attrVersionId,
        String sourceDocType,
        UUID sourceDocId,
        String sourceDocNo,
        UUID operatorId,
        String operatorName,
        boolean voided,
        String voidReason,
        int version,
        OffsetDateTime createdAt,
        UUID createdBy,
        OffsetDateTime updatedAt,
        UUID updatedBy,
        List<ActionInfo> availableActions) {
    public EquipmentEventRef {
        attrs = attrs == null ? null : attrs.deepCopy();
        availableActions = List.copyOf(availableActions);
    }

    @Override
    @Schema(hidden = true)
    public JsonNode attrs() {
        return attrs == null ? null : attrs.deepCopy();
    }

    public EquipmentEventRef withActions(List<ActionInfo> actions) {
        return new EquipmentEventRef(
                id,
                equipmentId,
                locationId,
                eventType,
                recordTypeCode,
                occurredAt,
                title,
                description,
                attrs,
                attrVersionId,
                sourceDocType,
                sourceDocId,
                sourceDocNo,
                operatorId,
                operatorName,
                voided,
                voidReason,
                version,
                createdAt,
                createdBy,
                updatedAt,
                updatedBy,
                actions);
    }

    public EquipmentEventRef markedVoided(String reason, UUID actor, OffsetDateTime at) {
        return new EquipmentEventRef(
                id,
                equipmentId,
                locationId,
                eventType,
                recordTypeCode,
                occurredAt,
                title,
                description,
                attrs,
                attrVersionId,
                sourceDocType,
                sourceDocId,
                sourceDocNo,
                operatorId,
                operatorName,
                true,
                reason,
                version + 1,
                createdAt,
                createdBy,
                at,
                actor,
                List.of());
    }
}
