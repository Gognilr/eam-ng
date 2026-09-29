package com.plant.eam.feature.api;

import com.plant.eam.common.api.DomainEvent;
import java.time.OffsetDateTime;
import java.util.UUID;

public record ModuleToggled(
        String moduleCode, boolean enabled, UUID operatorId, OffsetDateTime occurredAt)
        implements DomainEvent {}
