package com.plant.eam.asset.api;

import com.plant.eam.common.api.DomainEvent;
import java.time.OffsetDateTime;
import java.util.UUID;

/** B01第7节/Q-545：技术状况实际变化，消费者按提交后事件处理。 */
public record EquipmentTechStatusChanged(
        UUID equipmentId, String oldStatus, String newStatus, OffsetDateTime changedAt)
        implements DomainEvent {
    public static final String TYPE = "asset.equipment.tech-status-changed";
}
