package com.plant.eam.asset.api;

import com.plant.eam.lifecycle.api.ActionInfo;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

/** Q-452：全厂共享公开企业目录，不含型号或设备范围数据。 */
public record ManufacturerView(
        UUID id,
        String name,
        String shortName,
        String country,
        String contact,
        String remark,
        boolean enabled,
        int version,
        OffsetDateTime createdAt,
        UUID createdBy,
        OffsetDateTime updatedAt,
        UUID updatedBy,
        List<ActionInfo> availableActions) {
    public ManufacturerView {
        availableActions = List.copyOf(availableActions);
    }
}
