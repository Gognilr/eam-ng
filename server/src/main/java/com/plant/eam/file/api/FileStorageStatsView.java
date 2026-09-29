package com.plant.eam.file.api;

import java.time.OffsetDateTime;
import java.time.YearMonth;
import java.util.List;

public record FileStorageStatsView(List<VolumeStats> volumes) {

    public record VolumeStats(
            String code,
            String kind,
            String status,
            Long usedBytes,
            Long freeBytes,
            Long capacityBytes,
            OffsetDateTime lastCheckAt,
            OffsetDateTime estimatedFullAt,
            List<MonthGrowth> monthlyGrowth) {}

    public record MonthGrowth(YearMonth month, long addedBytes) {}
}
