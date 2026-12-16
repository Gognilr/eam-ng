package com.plant.eam.asset.api;

import java.time.OffsetDateTime;
import java.util.UUID;

/** W03：tagNo 是原位置的可见现值，不是当时文本快照；不返回内部安装来源 JSON。 */
public record EquipmentInstallationSummary(
        UUID id,
        UUID equipmentId,
        UUID locationId,
        String tagNo,
        OffsetDateTime installedAt,
        OffsetDateTime removedAt,
        OffsetDateTime createdAt) {}
