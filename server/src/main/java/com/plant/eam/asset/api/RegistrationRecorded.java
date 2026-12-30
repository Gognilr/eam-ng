package com.plant.eam.asset.api;

import java.util.UUID;

public record RegistrationRecorded(UUID equipment, UUID registration, int version)
        implements com.plant.eam.common.api.DomainEvent {}
