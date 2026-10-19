package com.plant.eam.asset.api;

import com.plant.eam.common.api.DomainEvent;
import java.time.OffsetDateTime;
import java.util.UUID;

/** B01第7节/Q-545：已完成安装的设备与位号，不携带位置或设备档案。 */
public record EquipmentInstalled(UUID equipmentId, UUID locationId, OffsetDateTime installedAt)
        implements DomainEvent {
    public static final String TYPE = "asset.equipment.installed";
}
