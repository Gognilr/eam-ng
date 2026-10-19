package com.plant.eam.iam.api;

import java.util.UUID;

public record UserRef(
        UUID id, UUID personId, UUID orgUnitId, UUID restrictedOrgId, boolean active) {}
