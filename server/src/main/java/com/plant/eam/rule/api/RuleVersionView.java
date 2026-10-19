package com.plant.eam.rule.api;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

/** 规则集版本及其规则行。 */
public record RuleVersionView(
        UUID id,
        UUID ruleSetId,
        int versionNo,
        String status,
        String hitPolicy,
        OffsetDateTime effectiveFrom,
        OffsetDateTime publishedAt,
        UUID publishedBy,
        String changeNote,
        long version,
        List<RuleRowView> rows) {
    public RuleVersionView {
        rows = List.copyOf(rows);
    }
}
