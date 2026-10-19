package com.plant.eam.rule.api;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 条件求值结果、逐叶轨迹及本次条件实际读取的事实。 */
public record RuleConditionResult(
        boolean matched, List<ConditionTrace> trace, Map<String, Object> factsUsed) {

    public RuleConditionResult {
        trace = List.copyOf(trace);
        factsUsed = Collections.unmodifiableMap(new LinkedHashMap<>(factsUsed));
    }
}
