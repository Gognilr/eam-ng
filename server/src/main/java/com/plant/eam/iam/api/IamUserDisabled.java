package com.plant.eam.iam.api;

import java.util.UUID;

/** Published when an account is disabled after its organization person leaves. */
public record IamUserDisabled(UUID userId, UUID personId, UUID changedBy) {}
