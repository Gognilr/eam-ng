package com.plant.eam.asset.api;

import com.plant.eam.lifecycle.api.ActionInfo;
import java.util.List;
import java.util.UUID;

/** Q-500：基础设备台账；扩展档案/子表/履历另由对应入口提供。 */
public record EquipmentRef(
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
        List<ActionInfo> availableActions) {
    public EquipmentRef {
        availableActions = List.copyOf(availableActions);
    }

    public EquipmentRef withActions(List<ActionInfo> actions) {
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
                actions);
    }

    public EquipmentRef withStatuses(String use, String tech, int newVersion) {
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
                use,
                tech,
                criticality,
                specialEquipment,
                usageBlocked,
                newVersion,
                List.of());
    }
}
