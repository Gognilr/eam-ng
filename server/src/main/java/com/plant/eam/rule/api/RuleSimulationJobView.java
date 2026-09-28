package com.plant.eam.rule.api;

import java.time.OffsetDateTime;
import java.util.UUID;

/** 批量规则试算任务状态，不含原始历史事实。 */
public record RuleSimulationJobView(
        UUID id,
        String ruleTypeCode,
        UUID draftVersionId,
        UUID currentVersionId,
        int lookbackMonths,
        String status,
        long scannedCount,
        long differenceCount,
        String errorSummary,
        OffsetDateTime startedAt,
        OffsetDateTime completedAt) {}
