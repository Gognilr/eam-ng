package com.plant.eam.search.api;

import java.time.OffsetDateTime;
import java.util.UUID;

public record SearchRebuildView(
        UUID id,
        String status,
        Integer indexedCount,
        OffsetDateTime createdAt,
        OffsetDateTime finishedAt) {}
