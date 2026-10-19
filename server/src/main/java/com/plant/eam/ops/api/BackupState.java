package com.plant.eam.ops.api;

import java.time.OffsetDateTime;

public record BackupState(
        boolean overdue, OffsetDateTime lastSuccess, long thresholdMinutes, String reason) {}
