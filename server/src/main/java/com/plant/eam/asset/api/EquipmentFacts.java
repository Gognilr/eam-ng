package com.plant.eam.asset.api;

import java.util.*;
import tools.jackson.databind.JsonNode;

/** B01第6节/Q-525：原设备事实，参数不按当前模板重解释；不是规则执行结果。 */
public record EquipmentFacts(
        UUID id,
        String equipCode,
        String name,
        String tagNo,
        UUID locationId,
        UUID classId,
        String specialtyCode,
        String domainCode,
        UUID ownerOrgId,
        UUID unitId,
        String useStatus,
        String techStatus,
        String criticality,
        boolean specialEquipment,
        boolean usageBlocked,
        int version,
        UUID manufacturerId,
        UUID modelId,
        UUID attrVersionId,
        JsonNode attr) {
    public EquipmentFacts {
        attr = attr == null ? null : attr.deepCopy();
    }

    @Override
    public JsonNode attr() {
        return attr == null ? null : attr.deepCopy();
    }

    public EquipmentRef equipment() {
        return new EquipmentRef(
                id,
                equipCode,
                name,
                tagNo,
                locationId,
                classId,
                specialtyCode,
                domainCode,
                ownerOrgId,
                unitId,
                useStatus,
                techStatus,
                criticality,
                specialEquipment,
                usageBlocked,
                version,
                List.of());
    }
}
