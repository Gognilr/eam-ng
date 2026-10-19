package com.plant.eam.notify.api;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/** A stable, module-declared event submitted for rule-based notification processing. */
public record NotifyEventCommand(
        UUID eventId, String eventCode, Map<String, Object> variables, String docType, UUID docId) {
    public NotifyEventCommand {
        variables = Collections.unmodifiableMap(new LinkedHashMap<>(variables));
    }
}
