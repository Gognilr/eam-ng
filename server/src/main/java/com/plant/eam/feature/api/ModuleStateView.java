package com.plant.eam.feature.api;

import java.time.OffsetDateTime;
import java.util.UUID;

public record ModuleStateView(
        String code,
        String name,
        String parentCode,
        boolean toggleable,
        boolean enabled,
        String degradationNote,
        OffsetDateTime changedAt,
        UUID changedBy,
        int version) {}
