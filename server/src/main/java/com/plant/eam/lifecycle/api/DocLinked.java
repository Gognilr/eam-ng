package com.plant.eam.lifecycle.api;

import com.plant.eam.common.api.DomainEvent;
import java.time.OffsetDateTime;
import java.util.UUID;

public record DocLinked(
        String fromType,
        UUID fromId,
        String fromNo,
        String toType,
        UUID toId,
        String toNo,
        LinkType linkType,
        OffsetDateTime at)
        implements DomainEvent {

    public static final String TYPE = "lifecycle.doc.linked";
}
