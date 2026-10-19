package com.plant.eam.print.api;

import java.util.Map;
import java.util.UUID;

public record PrintModelView(
        String templateCode,
        UUID versionId,
        int versionNo,
        String docType,
        UUID docId,
        String paper,
        String orientation,
        String templateHtml,
        String css,
        Map<String, Object> model,
        String html) {}
