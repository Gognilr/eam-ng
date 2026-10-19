package com.plant.eam.ops.api;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.OffsetDateTime;
import java.util.UUID;

@Schema(name = "MaintenanceNoticeView")
public record MaintenanceNoticeView(
        UUID id,
        OffsetDateTime createdAt,
        String title,
        OffsetDateTime plannedStartAt,
        OffsetDateTime expectedEndAt,
        String expectedImpact,
        String securityNote,
        int noticeWaitMinutes,
        String status,
        OffsetDateTime startedAt,
        OffsetDateTime endedAt,
        int version) {}
