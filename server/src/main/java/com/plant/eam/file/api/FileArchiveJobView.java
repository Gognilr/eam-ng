package com.plant.eam.file.api;

import java.util.List;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

public record FileArchiveJobView(
        UUID id,
        int year,
        List<String> categories,
        String targetVolumeCode,
        boolean deleteOnline,
        String status,
        int totalCount,
        int copiedCount,
        int verifiedCount,
        int failedCount,
        int skippedCount,
        JsonNode log) {}
