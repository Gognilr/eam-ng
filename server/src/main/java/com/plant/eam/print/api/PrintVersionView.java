package com.plant.eam.print.api;

import java.time.OffsetDateTime;
import java.util.*;

public record PrintVersionView(
        UUID id,
        UUID templateId,
        int versionNo,
        int version,
        String status,
        String html,
        String css,
        Map<String, Object> layout,
        Map<String, Object> sampleModel,
        OffsetDateTime publishedAt,
        List<String> availableActions) {}
