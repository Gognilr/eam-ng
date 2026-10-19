package com.plant.eam.lifecycle.api;

import java.time.OffsetDateTime;
import java.util.UUID;

public record StateLogEntry(
        String docType,
        UUID docId,
        String fromState,
        String toState,
        String event,
        boolean skipped,
        boolean auto,
        String comment,
        UUID operatorId,
        String operatorName,
        String ruleRefs,
        OffsetDateTime occurredAt) {}
