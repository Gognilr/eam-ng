package com.plant.eam.maint.api;

import java.time.OffsetDateTime;
import java.util.UUID;

/** 仅来源单回传。版本来自该工单已落库的动作。 */
public record WorkOrderProgress(
        UUID anomalyId,
        UUID branchId,
        UUID workOrderId,
        UUID equipmentId,
        String docNo,
        int version,
        String status,
        OffsetDateTime at)
        implements com.plant.eam.common.api.DomainEvent {
    public static final String TYPE = "maint.work-order.progress";
}
