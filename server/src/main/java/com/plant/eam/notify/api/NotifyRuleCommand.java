package com.plant.eam.notify.api;

import java.util.List;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

/** Rule configuration matching the P4 notification rule table. */
public record NotifyRuleCommand(
        UUID id,
        String name,
        String eventCode,
        JsonNode condition,
        JsonNode recipients,
        List<String> channels,
        List<Integer> advanceDays,
        String frequency,
        Integer repeatMinutes,
        JsonNode escalation,
        boolean ackRequired,
        boolean respectQuiet,
        String templateCode,
        String mergeKeyExpr,
        boolean enabled) {
    public NotifyRuleCommand {
        channels = channels == null ? List.of() : List.copyOf(channels);
        advanceDays = advanceDays == null ? null : List.copyOf(advanceDays);
    }
}
