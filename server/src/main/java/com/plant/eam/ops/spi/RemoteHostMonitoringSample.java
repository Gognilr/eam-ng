package com.plant.eam.ops.spi;

import java.math.BigDecimal;
import java.time.OffsetDateTime;

/** Q-381：由可信来源产生的安全观测；不含地址、凭据、证书、原始JSON或卷标识。 */
public record RemoteHostMonitoringSample(
        String hostRole,
        OffsetDateTime publishedAt,
        TimeOffsetSample time,
        TimeState timeState,
        BigDecimal timeThresholdSeconds,
        DiskState diskState,
        int diskThresholdPercent,
        BigDecimal maximumUsedPercent,
        boolean alarmRequired,
        String notification) {
    public enum TimeState {
        UNAVAILABLE,
        WITHIN_LIMIT,
        SKEW,
        INDETERMINATE,
        STALE
    }

    public enum DiskState {
        UNAVAILABLE,
        WITHIN_LIMIT,
        CAPACITY_WARNING,
        STALE
    }
}
