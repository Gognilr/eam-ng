package com.plant.eam.rule.domain;

import java.util.Map;
import java.util.UUID;

public record RuleRowDefinition(
        UUID id, int sequence, Map<String, Object> condition, Map<String, Object> outputs) {}
