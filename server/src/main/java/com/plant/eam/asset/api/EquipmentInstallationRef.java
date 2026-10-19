package com.plant.eam.asset.api;

import java.time.OffsetDateTime;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

/** B01第9节/Q-527：安装履历原位置及来源，JSON快照不可修改。 */
public record EquipmentInstallationRef(
        UUID id,
        UUID equipmentId,
        UUID locationId,
        OffsetDateTime installedAt,
        OffsetDateTime removedAt,
        JsonNode installSource,
        JsonNode removeSource,
        OffsetDateTime createdAt) {
    public EquipmentInstallationRef {
        installSource = installSource == null ? null : installSource.deepCopy();
        removeSource = removeSource == null ? null : removeSource.deepCopy();
    }

    @Override
    public JsonNode installSource() {
        return installSource == null ? null : installSource.deepCopy();
    }

    @Override
    public JsonNode removeSource() {
        return removeSource == null ? null : removeSource.deepCopy();
    }
}
