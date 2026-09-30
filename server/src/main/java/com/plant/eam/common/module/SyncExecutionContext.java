package com.plant.eam.common.module;

import java.util.UUID;

/** Server-authenticated context supplied to a source module's mobile sync capability. */
public record SyncExecutionContext(
        UUID userId,
        UUID personId,
        UUID orgUnitId,
        UUID deviceId,
        UUID ownerOrgId,
        UUID ownerUserId,
        String loginType,
        String deviceKind,
        String deviceMode) {}
