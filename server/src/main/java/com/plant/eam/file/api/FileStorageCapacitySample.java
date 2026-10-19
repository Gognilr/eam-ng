package com.plant.eam.file.api;

import java.time.OffsetDateTime;

public record FileStorageCapacitySample(
        String code,
        String state,
        Long usedBytes,
        Long capacityBytes,
        Integer warnPercent,
        OffsetDateTime observedAt) {}
