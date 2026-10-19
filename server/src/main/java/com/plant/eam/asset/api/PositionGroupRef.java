package com.plant.eam.asset.api;

import java.util.UUID;

public record PositionGroupRef(
        UUID id,
        String code,
        String name,
        UUID unitId,
        int maxParallelMaint,
        String remark,
        int version) {}
