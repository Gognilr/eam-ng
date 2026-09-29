package com.plant.eam.notify.api;

import java.util.List;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

public record NotifyRuleView(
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
        boolean enabled,
        int version) {}
