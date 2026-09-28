package com.plant.eam.approval.api;

import java.util.List;
import java.util.UUID;

/** P2.3.4 strategy configuration; only fields used by the selected type are accepted. */
public record ApproverStrategyDefinition(
        String type,
        String orgField,
        String orgType,
        String dutyCode,
        String specialtyField,
        String orgTag,
        String qualType,
        String locationField,
        Integer levelsUp,
        Integer minDutyRank,
        UUID orgId,
        String field,
        List<UUID> userIds) {

    public ApproverStrategyDefinition {
        userIds = userIds == null ? List.of() : List.copyOf(userIds);
    }
}
