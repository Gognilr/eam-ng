package com.plant.eam.schedule.api;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

public record RecurrenceRuleSpec(
        String ownerType,
        UUID ownerId,
        String objectType,
        UUID objectId,
        String triggerKind,
        String cycleMode,
        Integer intervalValue,
        String intervalUnit,
        JsonNode calendarSpec,
        BigDecimal runtimeIntervalHours,
        BigDecimal advanceRuntimeHours,
        Integer advanceDays,
        LocalDate anchorDate,
        LocalDate nextDueDate,
        BigDecimal nextDueRuntime,
        boolean paused,
        String pauseReason,
        boolean enabled) {}
