package com.plant.eam.attr.api;

import java.util.List;
import java.util.UUID;

public record AttrTemplateDetail(
        UUID id,
        String code,
        String name,
        String targetKind,
        String targetRef,
        UUID currentVersionId,
        String description,
        boolean enabled,
        long version,
        List<AttrVersionView> versions) {
    public AttrTemplateDetail {
        versions = List.copyOf(versions);
    }
}
