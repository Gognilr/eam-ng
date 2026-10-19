package com.plant.eam.file.app;

import com.plant.eam.file.api.FilePayload;

public record FileRangePayload(FilePayload payload, String contentRange) {}
