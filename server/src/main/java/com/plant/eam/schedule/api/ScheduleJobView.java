package com.plant.eam.schedule.api;

import java.time.OffsetDateTime;
import java.util.UUID;

public record ScheduleJobView(
        UUID id,
        String jobCode,
        OffsetDateTime startedAt,
        OffsetDateTime finishedAt,
        String status,
        Integer items,
        String message,
        boolean manual) {}
