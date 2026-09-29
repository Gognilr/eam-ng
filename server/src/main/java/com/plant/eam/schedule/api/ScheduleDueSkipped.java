package com.plant.eam.schedule.api;

import com.plant.eam.common.api.DomainEvent;
import java.time.OffsetDateTime;
import java.util.UUID;

public record ScheduleDueSkipped(
        UUID dueId, String ownerType, UUID ownerId, String reason, OffsetDateTime occurredAt)
        implements DomainEvent {}
