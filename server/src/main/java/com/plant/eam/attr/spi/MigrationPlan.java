package com.plant.eam.attr.spi;

import java.util.UUID;
import tools.jackson.databind.JsonNode;

public record MigrationPlan(
        UUID templateId,
        UUID fromVersionId,
        UUID toVersionId,
        String targetKind,
        String targetRef,
        JsonNode mapping) {}
