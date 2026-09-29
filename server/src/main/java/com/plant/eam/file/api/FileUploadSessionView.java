package com.plant.eam.file.api;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

public record FileUploadSessionView(
        UUID fileId, int chunkSize, List<Integer> received, OffsetDateTime expiresAt) {}
