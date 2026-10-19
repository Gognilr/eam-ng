package com.plant.eam.ops.spi;

import java.time.OffsetDateTime;
import java.util.UUID;

/** 业务模块计算自身已授权的汇总，不向运维暴露记录正文。 */
public interface UsageMetricProvider {
    String code();

    Double value(UUID actorId, OffsetDateTime from, OffsetDateTime to);
}
