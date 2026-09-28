package com.plant.eam.attr.api;

import java.time.OffsetDateTime;
import java.util.Map;
import java.util.UUID;

public record AttrVersionView(
        UUID id,
        UUID templateId,
        int versionNo,
        String status,
        Map<String, Object> definition,
        String changeNote,
        OffsetDateTime publishedAt,
        UUID publishedBy,
        long version) {}
