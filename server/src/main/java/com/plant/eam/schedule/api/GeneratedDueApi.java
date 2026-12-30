package com.plant.eam.schedule.api;

import java.util.UUID;

public interface GeneratedDueApi {
    void reopen(UUID dueId, String type, UUID document);

    RecurrenceRuleView rule(UUID id);
}
