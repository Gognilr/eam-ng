package com.plant.eam.asset.api;

import com.plant.eam.common.api.DomainEvent;
import java.time.OffsetDateTime;
import java.util.UUID;

/** B01第7节/Q-545：实际使用状态变化；新建的初始值不构成状态变化。 */
public record EquipmentUseStatusChanged(
        UUID equipmentId, String oldStatus, String newStatus, OffsetDateTime changedAt)
        implements DomainEvent {
    public static final String TYPE = "asset.equipment.use-status-changed";
}
