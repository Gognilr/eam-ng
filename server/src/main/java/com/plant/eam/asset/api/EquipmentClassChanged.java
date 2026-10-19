package com.plant.eam.asset.api;

import com.plant.eam.common.api.DomainEvent;
import java.time.OffsetDateTime;
import java.util.UUID;

/** B01第7节/Q-539/Q-545：普通维护实际换子类后通知，不触发自动迁移或重评。 */
public record EquipmentClassChanged(
        UUID equipmentId, UUID oldClassId, UUID newClassId, OffsetDateTime changedAt)
        implements DomainEvent {
    public static final String TYPE = "asset.equipment.class-changed";
}
