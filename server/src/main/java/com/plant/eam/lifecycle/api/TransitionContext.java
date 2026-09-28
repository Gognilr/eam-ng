package com.plant.eam.lifecycle.api;

import java.util.Map;
import java.util.Set;
import java.util.UUID;

public record TransitionContext(
        UUID docId,
        Set<String> permissions,
        UUID operatorId,
        String operatorName,
        boolean online,
        String comment,
        Map<String, UUID> pinnedRuleVersions,
        boolean automatic) {

    public TransitionContext {
        permissions = Set.copyOf(permissions);
        pinnedRuleVersions = Map.copyOf(pinnedRuleVersions);
    }

    public TransitionContext(
            UUID docId,
            Set<String> permissions,
            UUID operatorId,
            String operatorName,
            boolean online,
            String comment,
            Map<String, UUID> pinnedRuleVersions) {
        this(
                docId,
                permissions,
                operatorId,
                operatorName,
                online,
                comment,
                pinnedRuleVersions,
                false);
    }

    public static TransitionContext automatic(UUID docId) {
        return new TransitionContext(docId, Set.of(), null, null, false, null, Map.of(), true);
    }
}
