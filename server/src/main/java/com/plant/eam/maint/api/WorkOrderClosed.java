package com.plant.eam.maint.api;

import com.plant.eam.common.api.DomainEvent;
import java.time.OffsetDateTime;
import java.util.UUID;

/** B04 §8 按工单编号幂等处理，只在验收关闭时发布。 */
public record WorkOrderClosed(UUID workOrderId, UUID equipmentId, OffsetDateTime closedAt)
        implements DomainEvent {
    public static final String TYPE = "maint.work-order.closed";
}
