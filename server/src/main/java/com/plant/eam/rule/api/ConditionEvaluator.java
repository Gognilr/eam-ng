package com.plant.eam.rule.api;

import com.plant.eam.common.module.ModuleRuleFactDef;
import java.util.List;
import tools.jackson.databind.JsonNode;

/** 规则条件验证和内存求值接口。 */
public interface ConditionEvaluator {

    void validate(JsonNode condition, List<ModuleRuleFactDef> catalog);

    RuleConditionResult evaluate(JsonNode condition, Facts facts, List<ModuleRuleFactDef> catalog);

    default boolean test(JsonNode condition, Facts facts, List<ModuleRuleFactDef> catalog) {
        return evaluate(condition, facts, catalog).matched();
    }
}
