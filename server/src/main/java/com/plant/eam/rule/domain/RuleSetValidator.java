package com.plant.eam.rule.domain;

import java.util.List;
import java.util.Set;

public final class RuleSetValidator {

    public void requireFallback(List<RuleRowDefinition> rows, List<String> requiredOutputs) {
        if (rows.isEmpty()) {
            throw new IllegalArgumentException("规则集必须包含兜底行");
        }
        RuleRowDefinition last = rows.getLast();
        if (!Boolean.TRUE.equals(last.condition().get("always"))) {
            throw new IllegalArgumentException("规则集最后一行必须是 always 兜底行");
        }
        Set<String> outputKeys = last.outputs().keySet();
        if (!outputKeys.containsAll(requiredOutputs)) {
            throw new IllegalArgumentException("兜底行缺少必需输出");
        }
    }
}
