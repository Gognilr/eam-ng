package com.plant.eam.print.api;

import java.time.OffsetDateTime;
import java.util.UUID;

public record PrintJobView(
        UUID id,
        String status,
        int version,
        UUID fileId,
        OffsetDateTime createdAt,
        OffsetDateTime finishedAt) {}
