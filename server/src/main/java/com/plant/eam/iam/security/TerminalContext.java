package com.plant.eam.iam.security;

import java.util.UUID;

/** Server-resolved terminal identity, created only from a trusted proxy certificate header. */
public record TerminalContext(
        UUID deviceId,
        String deviceNo,
        String deviceKind,
        String mode,
        UUID ownerOrgId,
        UUID ownerUserId,
        String status,
        String fingerprint) {}
