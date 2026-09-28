package com.plant.eam.common.module;

/** One fact available to a module's rule-set type. */
public record ModuleRuleFactDef(
        String key,
        String label,
        RuleFactType type,
        String dictType,
        String group,
        String description,
        String pickerKind) {}
