package com.plant.eam.maint.api;

import java.time.OffsetDateTime;
import java.util.UUID;

public interface ComplianceOrderApi {
    UUID correction(
            UUID task,
            int version,
            UUID equipment,
            UUID location,
            OffsetDateTime found,
            String issue,
            String type);

    boolean closed(UUID task, UUID order, UUID equipment);
}
