package com.plant.eam.schedule.api;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

public record RecurrenceRuleView(
        UUID id,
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
        int advanceDays,
        LocalDate anchorDate,
        LocalDate lastPlannedDate,
        OffsetDateTime lastDoneAt,
        BigDecimal lastDoneRuntime,
        LocalDate nextDueDate,
        BigDecimal nextDueRuntime,
        boolean paused,
        String pauseReason,
        boolean enabled,
        int version) {}
