package com.plant.eam.asset.api;

import com.plant.eam.common.api.DomainEvent;
import java.time.OffsetDateTime;
import java.util.UUID;

/** B01第7节/Q-545：首次建账提交后通知，完整档案经EquipmentApi读取。 */
public record EquipmentCreated(UUID equipmentId, UUID classId, OffsetDateTime createdAt)
        implements DomainEvent {
    public static final String TYPE = "asset.equipment.created";
}
