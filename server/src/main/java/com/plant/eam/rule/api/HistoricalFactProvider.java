package com.plant.eam.rule.api;

import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;

/** 由单据归属模块实现，按发起人当前数据范围提供历史事实。 */
public interface HistoricalFactProvider {
    String docType();

    Optional<HistoricalFact> load(UUID actorId, UUID docId);

    HistoryPage loadRecent(UUID actorId, OffsetDateTime since, HistoryCursor cursor, int pageSize);
}
