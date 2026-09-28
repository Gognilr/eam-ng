package com.plant.eam.rule.api;

import java.util.List;
import java.util.UUID;

/** 规则集概要及版本目录。 */
public record RuleSetDetail(
        UUID id,
        String typeCode,
        String name,
        String description,
        UUID currentVersionId,
        List<RuleVersionView> versions) {
    public RuleSetDetail {
        versions = List.copyOf(versions);
    }
}
