package com.plant.eam.attr.api;

import java.util.UUID;

public record AttrTemplateSummary(
        UUID id,
        String code,
        String name,
        String targetKind,
        String targetRef,
        UUID currentVersionId,
        Integer currentVersionNo,
        String description,
        boolean enabled,
        long version) {}
