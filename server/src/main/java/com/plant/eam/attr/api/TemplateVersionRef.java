package com.plant.eam.attr.api;

import java.util.UUID;
import tools.jackson.databind.JsonNode;

public record TemplateVersionRef(
        UUID templateId,
        UUID versionId,
        int versionNo,
        String targetKind,
        String targetRef,
        JsonNode definition) {}
