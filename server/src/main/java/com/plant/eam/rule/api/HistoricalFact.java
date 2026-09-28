package com.plant.eam.rule.api;

import java.time.OffsetDateTime;
import java.util.UUID;

/** 单据归属模块按调用者数据范围返回的历史事实。 */
public record HistoricalFact(UUID docId, OffsetDateTime createdAt, Facts facts) {}
