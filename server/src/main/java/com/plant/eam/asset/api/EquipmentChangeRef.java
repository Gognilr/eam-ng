package com.plant.eam.asset.api;

import com.plant.eam.lifecycle.api.ActionInfo;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.media.SchemaProperty;
import java.time.*;
import java.util.*;
import tools.jackson.databind.JsonNode;

/** B01/Q-566：原申请快照，当前设备档案变化不改历史。 */
@SchemaProperty(
        name = "ruleVersions",
        schema =
                @Schema(
                        types = {"object", "null"},
                        additionalProperties = Schema.AdditionalPropertiesValue.TRUE))
public record EquipmentChangeRef(
        UUID id,
        OffsetDateTime createdAt,
        UUID createdBy,
        OffsetDateTime updatedAt,
        UUID updatedBy,
        int version,
        String docNo,
        String status,
        String changeType,
        UUID equipmentId,
        String equipmentCode,
        String equipmentName,
        UUID fromLocationId,
        UUID toLocationId,
        UUID fromOwnerOrgId,
        UUID toOwnerOrgId,
        UUID ownerOrgId,
        String specialtyCode,
        String domainCode,
        String statusBefore,
        String statusAfter,
        String reason,
        LocalDate plannedAt,
        OffsetDateTime executedAt,
        UUID applicantId,
        String applicantName,
        UUID applicantOrgId,
        @Schema(hidden = true) JsonNode ruleVersions,
        String sourceDocType,
        UUID sourceDocId,
        List<ActionInfo> availableActions) {
    public EquipmentChangeRef {
        ruleVersions = ruleVersions == null ? null : ruleVersions.deepCopy();
        availableActions = List.copyOf(availableActions);
    }

    @Override
    @Schema(hidden = true)
    public JsonNode ruleVersions() {
        return ruleVersions == null ? null : ruleVersions.deepCopy();
    }

    /** Q-575：补全服务器计算的可用动作；不改变字段集。 */
    public EquipmentChangeRef withActions(List<ActionInfo> value) {
        return new EquipmentChangeRef(
                id,
                createdAt,
                createdBy,
                updatedAt,
                updatedBy,
                version,
                docNo,
                status,
                changeType,
                equipmentId,
                equipmentCode,
                equipmentName,
                fromLocationId,
                toLocationId,
                fromOwnerOrgId,
                toOwnerOrgId,
                ownerOrgId,
                specialtyCode,
                domainCode,
                statusBefore,
                statusAfter,
                reason,
                plannedAt,
                executedAt,
                applicantId,
                applicantName,
                applicantOrgId,
                ruleVersions,
                sourceDocType,
                sourceDocId,
                value);
    }
}
