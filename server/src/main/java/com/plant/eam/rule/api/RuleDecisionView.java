package com.plant.eam.rule.api;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public record RuleDecisionView(
        UUID id,
        String ruleTypeCode,
        UUID versionId,
        List<UUID> matchedRowIds,
        Map<String, Object> outputs,
        Map<String, Object> factsDigest,
        OffsetDateTime evaluatedAt) {
    public RuleDecisionView {
        matchedRowIds = List.copyOf(matchedRowIds);
        outputs = Map.copyOf(outputs);
        factsDigest = Map.copyOf(factsDigest);
    }
}
