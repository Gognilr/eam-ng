package com.plant.eam.lifecycle.api;

import com.plant.eam.common.api.DomainEvent;
import java.time.OffsetDateTime;
import java.util.UUID;

public record DocStateChanged(
        String docType,
        UUID docId,
        String docNo,
        String fromState,
        String toState,
        TerminalKind terminal,
        OffsetDateTime at)
        implements DomainEvent {

    public static final String TYPE = "lifecycle.doc.state-changed";
}
