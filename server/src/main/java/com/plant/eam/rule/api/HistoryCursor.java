package com.plant.eam.rule.api;

import java.time.OffsetDateTime;
import java.util.UUID;

/** 历史单据按创建时间和编号稳定分页的游标。 */
public record HistoryCursor(OffsetDateTime createdAt, UUID docId) {}
