package com.plant.eam.asset.api;

import java.time.OffsetDateTime;
import java.util.UUID;

public record LocationOwnerHistory(
        UUID id,
        UUID locationId,
        UUID oldOwnerOrgId,
        UUID newOwnerOrgId,
        int affectedCount,
        String reason,
        UUID changedBy,
        OffsetDateTime changedAt) {}
