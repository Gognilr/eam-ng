package com.plant.eam.ops.api;

import java.time.OffsetDateTime;

public record BackupState(
        boolean overdue,
        OffsetDateTime lastSuccess,
        long thresholdMinutes,
        String reason,
        java.time.LocalDate evaluatedDay,
        DailyFull dailyFull) {
    public record DailyFull(
            java.time.LocalDate plannedDay,
            java.util.UUID runId,
            String backupId,
            String backupManifestSha256,
            OffsetDateTime finishedAt) {}
}
