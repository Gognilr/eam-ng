package com.plant.eam.rule.api;

/** 单个叶子条件的求值轨迹。 */
public record ConditionTrace(
        String fact, String operator, Object actual, Object expected, boolean matched) {}
