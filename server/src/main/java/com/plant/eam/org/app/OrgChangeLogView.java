package com.plant.eam.org.app;

import java.time.OffsetDateTime;
import java.util.UUID;

public record OrgChangeLogView(
        UUID id,
        String changeType,
        String beforeValue,
        String afterValue,
        String reason,
        UUID changedBy,
        OffsetDateTime changedAt) {}
