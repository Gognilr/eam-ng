package com.plant.eam.schedule.api;

import com.plant.eam.common.api.DomainEvent;
import java.time.OffsetDateTime;
import java.util.UUID;

public record ScheduleDueDone(
        UUID dueId, String ownerType, UUID ownerId, OffsetDateTime doneAt, Boolean onTime)
        implements DomainEvent {}
