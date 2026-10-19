package com.plant.eam.ops.api;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.OffsetDateTime;

@Schema(description = "本机健康任务最新可信记录，过期或不可用不能代表当前运行正常")
public record HealthMonitorView(
        @Schema(
                        requiredMode = Schema.RequiredMode.REQUIRED,
                        allowableValues = {
                            "UP",
                            "DOWN",
                            "MONITOR_FAILED",
                            "SKIPPED_MAINTENANCE",
                            "UNRESOLVED_MAINTENANCE",
                            "STALE",
                            "UNAVAILABLE"
                        })
                String status,
        @Schema(
                        requiredMode = Schema.RequiredMode.REQUIRED,
                        types = {"string", "null"},
                        format = "date-time")
                @JsonInclude(JsonInclude.Include.ALWAYS)
                OffsetDateTime observedAt,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) int consecutiveFailures,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) boolean restartAttempted,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) boolean restartSucceeded,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) boolean restartBlocked,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) boolean alarmRequired,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "当前告警周期的站内记录已提交，不代表推送送达")
                boolean notificationRecorded) {}
