package com.plant.eam.org.api;

import java.util.Set;
import java.util.UUID;

/** Organization reference shared with other modules. */
public record OrgUnitRef(
        UUID id,
        UUID parentId,
        String path,
        int depth,
        String code,
        String name,
        String typeCode,
        String status,
        long version,
        Set<String> tags) {

    public OrgUnitRef {
        tags = Set.copyOf(tags);
    }
}
