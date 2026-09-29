package com.plant.eam.schedule.api;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

public interface ScheduleApi {

    UUID upsertRule(RecurrenceRuleSpec spec);

    void pause(UUID ruleId, String reason);

    void resume(UUID ruleId);

    void markGenerated(UUID dueId, String generatedDocType, UUID generatedDocId);

    void markDone(UUID dueId, OffsetDateTime doneAt, BigDecimal runtimeHoursOrNull);

    void defer(UUID dueId, LocalDate newDate, String reason);

    void skip(UUID dueId, String reason);

    void setNextDue(UUID ruleId, LocalDate nextDueDate, String reason);

    List<DueView> upcoming(String ownerType, LocalDate until);
}
