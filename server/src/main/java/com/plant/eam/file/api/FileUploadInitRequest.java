package com.plant.eam.file.api;

import java.util.UUID;

public record FileUploadInitRequest(
        UUID fileId,
        String category,
        String originalName,
        long totalSize,
        String expectedSha256,
        UUID deviceId) {}
