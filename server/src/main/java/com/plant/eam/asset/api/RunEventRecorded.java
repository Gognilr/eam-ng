package com.plant.eam.asset.api;

import com.plant.eam.common.api.DomainEvent;
import java.time.OffsetDateTime;
import java.util.UUID;

/** B01 §7。订阅者按事件号和版本防重，作废时重取运行事实。 */
public record RunEventRecorded(
        UUID equipmentId,
        UUID eventId,
        RunEventType eventType,
        OffsetDateTime occurredAt,
        boolean voided,
        int version)
        implements DomainEvent {
    public static final String TYPE = "asset.run-event.recorded";
}
