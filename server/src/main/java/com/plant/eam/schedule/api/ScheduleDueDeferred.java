package com.plant.eam.schedule.api;

import com.plant.eam.common.api.DomainEvent;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.UUID;

public record ScheduleDueDeferred(
        UUID dueId, String ownerType, UUID ownerId, LocalDate deferredTo, OffsetDateTime occurredAt)
        implements DomainEvent {}
