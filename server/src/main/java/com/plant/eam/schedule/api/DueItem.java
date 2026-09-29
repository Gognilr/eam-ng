package com.plant.eam.schedule.api;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

public record DueItem(
        UUID id,
        UUID ruleId,
        String ownerType,
        UUID ownerId,
        String objectType,
        UUID objectId,
        LocalDate dueDate,
        BigDecimal dueRuntime,
        int deferCount,
        String remark) {}
