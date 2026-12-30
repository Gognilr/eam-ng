package com.plant.eam.asset.api;

import static io.swagger.v3.oas.annotations.media.Schema.RequiredMode.REQUIRED;

import com.plant.eam.lifecycle.api.ActionInfo;
import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;
import java.time.*;
import java.util.List;
import java.util.UUID;

/** [from,to) 内的明细只返回有运行事实的日期。累计、运行标记截至 to，操作资格按当前设备。 */
public record RuntimeView(
        @Schema(requiredMode = REQUIRED) UUID equipmentId,
        @Schema(requiredMode = REQUIRED) int equipmentVersion,
        @Schema(requiredMode = REQUIRED) OffsetDateTime from,
        @Schema(requiredMode = REQUIRED) OffsetDateTime to,
        @Schema(requiredMode = REQUIRED) boolean running,
        @Schema(requiredMode = REQUIRED) boolean needsReview,
        @Schema(requiredMode = REQUIRED) long runMicros,
        @Schema(requiredMode = REQUIRED) BigDecimal runHours,
        @Schema(requiredMode = REQUIRED) int startCount,
        @Schema(requiredMode = REQUIRED) long cumulativeMicros,
        @Schema(requiredMode = REQUIRED) BigDecimal cumulativeHours,
        @Schema(requiredMode = REQUIRED) List<RuntimeDay> days,
        @Schema(requiredMode = REQUIRED) List<RuntimeMonth> months,
        @Schema(requiredMode = REQUIRED) List<RuntimeSegment> segments,
        @Schema(requiredMode = REQUIRED) List<ActionInfo> availableActions) {
    public record RuntimeSegment(
            UUID startId,
            OffsetDateTime start,
            UUID stopId,
            OffsetDateTime stop,
            UUID conflictId,
            OffsetDateTime conflict,
            OffsetDateTime from,
            OffsetDateTime to) {}

    public record RuntimeDay(
            @Schema(requiredMode = REQUIRED) LocalDate day,
            @Schema(requiredMode = REQUIRED) long runMicros,
            @Schema(requiredMode = REQUIRED) BigDecimal runHours,
            @Schema(requiredMode = REQUIRED) int startCount) {}

    public record RuntimeMonth(
            @Schema(requiredMode = REQUIRED) String month,
            @Schema(requiredMode = REQUIRED) long runMicros,
            @Schema(requiredMode = REQUIRED) BigDecimal runHours,
            @Schema(requiredMode = REQUIRED) int startCount) {}
}
