package com.plant.eam.lifecycle.api;

import java.time.OffsetDateTime;
import java.util.UUID;

public record DocLink(
        UUID id,
        DocRef from,
        DocRef to,
        LinkType linkType,
        OffsetDateTime createdAt,
        UUID createdBy) {}
