package com.plant.eam.asset.api;

import com.plant.eam.lifecycle.api.ActionInfo;
import java.util.List;
import java.util.UUID;

public record LocationRef(
        UUID id,
        UUID parentId,
        String nodeType,
        String code,
        String tagNo,
        String name,
        String path,
        int depth,
        UUID ownerOrgId,
        UUID effectiveOwnerOrgId,
        UUID unitId,
        String status,
        String statusName,
        int version,
        String mainItemNo,
        String relationType,
        UUID positionGroupId,
        boolean inspectionPoint,
        String tagSource,
        String supplementBasis,
        String description,
        int sort,
        List<ActionInfo> availableActions) {
    public LocationRef {
        availableActions = List.copyOf(availableActions);
    }
}
