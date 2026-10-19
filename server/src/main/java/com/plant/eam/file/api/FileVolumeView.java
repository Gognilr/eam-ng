package com.plant.eam.file.api;

import java.time.OffsetDateTime;

public record FileVolumeView(
        String code,
        String name,
        String rootPath,
        String kind,
        String status,
        Long capacityBytes,
        Long observedCapacityBytes,
        Integer warnPercent,
        Long usedBytes,
        Long freeBytes,
        OffsetDateTime lastCheckAt,
        String description) {}
