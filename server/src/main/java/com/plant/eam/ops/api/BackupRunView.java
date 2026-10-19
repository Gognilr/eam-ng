package com.plant.eam.ops.api;

import java.time.OffsetDateTime;
import java.util.UUID;

public record BackupRunView(
        UUID id,
        String kind,
        OffsetDateTime startedAt,
        OffsetDateTime finishedAt,
        String status,
        Long sizeBytes,
        String target,
        String message,
        String sourceFile) {}
