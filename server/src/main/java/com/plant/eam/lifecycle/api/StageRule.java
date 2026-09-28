package com.plant.eam.lifecycle.api;

import com.plant.eam.rule.api.Facts;
import java.util.function.Function;

public record StageRule<D>(
        String stageCode,
        String ruleTypeCode,
        String outputKey,
        Function<D, Facts> factsProvider) {}
