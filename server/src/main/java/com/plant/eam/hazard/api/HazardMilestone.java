package com.plant.eam.hazard.api;

import com.plant.eam.common.api.DomainEvent;
import java.time.OffsetDateTime;
import java.util.UUID;

/** B08 受理方按原件与版本去重，业务明细须重读当前范围。 */
public record HazardMilestone(String type, UUID hazardId, int version, OffsetDateTime occurredAt)
        implements DomainEvent {
    public static final String MAJOR = "hazard.hazard.major-confirmed";
    public static final String CLOSED = "hazard.hazard.closed";
}
