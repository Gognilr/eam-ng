package com.plant.eam.schedule.api;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.UUID;

public record DueView(
        UUID id,
        UUID ruleId,
        String ownerType,
        UUID ownerId,
        LocalDate dueDate,
        BigDecimal dueRuntime,
        String status,
        String generatedDocType,
        UUID generatedDocId,
        OffsetDateTime generatedAt,
        OffsetDateTime doneAt,
        Boolean onTime,
        LocalDate deferredTo,
        int deferCount,
        String remark) {}
