package com.plant.eam.file.api;

import java.util.UUID;

public record FileInfo(
        UUID id, String originalName, String mimeType, String category, String thumbnailUrl) {}
