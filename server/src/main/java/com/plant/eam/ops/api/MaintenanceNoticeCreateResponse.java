package com.plant.eam.ops.api;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.OffsetDateTime;

@Schema(name = "MaintenanceNoticeCreateResponse")
public record MaintenanceNoticeCreateResponse(
        MaintenanceNoticeView notice, OffsetDateTime serverTime, int waitMinutes) {}
