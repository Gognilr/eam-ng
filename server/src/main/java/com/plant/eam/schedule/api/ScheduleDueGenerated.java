package com.plant.eam.schedule.api;

import com.plant.eam.common.api.DomainEvent;
import java.time.OffsetDateTime;
import java.util.UUID;

public record ScheduleDueGenerated(
        UUID dueId, String ownerType, UUID ownerId, OffsetDateTime occurredAt)
        implements DomainEvent {}
