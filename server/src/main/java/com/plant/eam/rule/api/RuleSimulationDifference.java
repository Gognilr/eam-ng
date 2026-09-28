package com.plant.eam.rule.api;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/** 两个规则版本针对一张历史单据的脱敏差异。 */
public record RuleSimulationDifference(
        String docType,
        UUID docId,
        List<UUID> currentMatchedRowIds,
        List<UUID> draftMatchedRowIds,
        Map<String, Object> currentOutputs,
        Map<String, Object> draftOutputs) {
    public RuleSimulationDifference {
        currentMatchedRowIds = List.copyOf(currentMatchedRowIds);
        draftMatchedRowIds = List.copyOf(draftMatchedRowIds);
        currentOutputs = Map.copyOf(currentOutputs);
        draftOutputs = Map.copyOf(draftOutputs);
    }
}
