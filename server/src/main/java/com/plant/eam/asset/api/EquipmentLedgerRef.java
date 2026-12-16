package com.plant.eam.asset.api;

import java.time.OffsetDateTime;
import java.util.UUID;

/** W02：id 始终是实物主键。按历史展开时另给出原安装主键，已拆段不回填今日状态。 */
public record EquipmentLedgerRef(
        UUID id,
        String equipCode,
        String name,
        String tagNo,
        UUID locationId,
        UUID installationId,
        OffsetDateTime installedAt,
        OffsetDateTime removedAt,
        String useStatus,
        String techStatus) {}
