package com.plant.eam.asset.api;

import com.plant.eam.lifecycle.api.ActionInfo;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.media.SchemaProperty;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import tools.jackson.databind.JsonNode;

/** Q-508：设备自有通用档案与原参数；后续专门登记/评估能力按所属包接续。 */
@SchemaProperty(
        name = "attrs",
        schema =
                @Schema(
                        types = {"object", "null"},
                        additionalProperties = Schema.AdditionalPropertiesValue.TRUE))
public record EquipmentArchiveRef(
        UUID id,
        OffsetDateTime createdAt,
        UUID createdBy,
        OffsetDateTime updatedAt,
        UUID updatedBy,
        int version,
        long syncSeq,
        String equipCode,
        String name,
        UUID classId,
        String specialtyCode,
        String domainCode,
        UUID locationId,
        String tagNo,
        UUID ownerOrgId,
        UUID unitId,
        UUID manufacturerId,
        UUID modelId,
        String serialNo,
        LocalDate manufactureDate,
        LocalDate commissionDate,
        String useStatus,
        String techStatus,
        String criticality,
        OffsetDateTime criticalityAt,
        boolean specialEquipment,
        String seKindCode,
        String seCatalogCode,
        String assetCategoryCode,
        String finAssetNo,
        String designTagNo,
        Integer dynamicSealCount,
        Integer staticSealCount,
        boolean usageBlocked,
        String usageBlockReason,
        boolean running,
        BigDecimal cumulativeRuntimeHours,
        OffsetDateTime lastRunEventAt,
        @Schema(hidden = true) JsonNode attrs,
        UUID attrVersionId,
        OffsetDateTime qrPrintedAt,
        String remark,
        List<ActionInfo> availableActions) {
    public EquipmentArchiveRef {
        attrs = attrs == null ? null : attrs.deepCopy();
        availableActions = List.copyOf(availableActions);
    }

    @Override
    @Schema(hidden = true)
    public JsonNode attrs() {
        return attrs == null ? null : attrs.deepCopy();
    }

    public EquipmentArchiveRef withActions(List<ActionInfo> actions) {
        return new EquipmentArchiveRef(
                id,
                createdAt,
                createdBy,
                updatedAt,
                updatedBy,
                version,
                syncSeq,
                equipCode,
                name,
                classId,
                specialtyCode,
                domainCode,
                locationId,
                tagNo,
                ownerOrgId,
                unitId,
                manufacturerId,
                modelId,
                serialNo,
                manufactureDate,
                commissionDate,
                useStatus,
                techStatus,
                criticality,
                criticalityAt,
                specialEquipment,
                seKindCode,
                seCatalogCode,
                assetCategoryCode,
                finAssetNo,
                designTagNo,
                dynamicSealCount,
                staticSealCount,
                usageBlocked,
                usageBlockReason,
                running,
                cumulativeRuntimeHours,
                lastRunEventAt,
                attrs,
                attrVersionId,
                qrPrintedAt,
                remark,
                actions);
    }
}
