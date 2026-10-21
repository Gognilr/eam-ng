package com.plant.eam.asset.api;

import com.plant.eam.common.api.DomainEvent;
import java.time.OffsetDateTime;
import java.util.UUID;

/** B01第7节/Q-582：已拆下设备和原位置，沿原事务发布。 */
public record EquipmentRemoved(UUID equipmentId, UUID locationId, OffsetDateTime removedAt)
        implements DomainEvent {
    public static final String TYPE = "asset.equipment.removed";
}
