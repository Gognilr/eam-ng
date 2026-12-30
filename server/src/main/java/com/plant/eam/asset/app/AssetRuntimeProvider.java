package com.plant.eam.asset.app;

import com.plant.eam.schedule.spi.RuntimeProvider;
import java.math.BigDecimal;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** P4 运行小时规则扫描专用，不经 HTTP 暴露。缺实物、时间超前或配对不完整时由周期引擎按不可用处理。 */
@Component
class AssetRuntimeProvider implements RuntimeProvider {
    private final RunEventStore events;
    private final Clock clock;

    AssetRuntimeProvider(RunEventStore events, Clock clock) {
        this.events = events;
        this.clock = clock;
    }

    @Override
    @Transactional(readOnly = true)
    public BigDecimal cumulativeHours(UUID equipmentId, OffsetDateTime at) {
        if (equipmentId == null
                || at == null
                || at.toInstant().isAfter(clock.instant())
                || !events.exists(equipmentId)) return null;
        var line = events.timeline(equipmentId);
        if (line.needsReview()) return null;
        return line.cumulative(at.toInstant().truncatedTo(ChronoUnit.MICROS)).hours();
    }
}
