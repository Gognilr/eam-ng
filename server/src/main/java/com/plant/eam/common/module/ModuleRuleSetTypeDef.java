package com.plant.eam.common.module;

import java.util.List;
import java.util.Set;

/** Rule-set metadata declared by a module. */
public record ModuleRuleSetTypeDef(
        String code,
        String name,
        String docType,
        List<ModuleRuleFactDef> facts,
        List<ModuleRuleOutputDef> outputs,
        Set<RuleHitPolicy> allowedHitPolicies,
        RuleHitPolicy defaultHitPolicy,
        String specRef) {

    public ModuleRuleSetTypeDef {
        facts = List.copyOf(facts);
        outputs = List.copyOf(outputs);
        allowedHitPolicies = Set.copyOf(allowedHitPolicies);
    }
}
