package com.plant.eam.common.module;

/** One output declared by a module's rule-set type. */
public record ModuleRuleOutputDef(
        String key,
        String label,
        RuleOutputType type,
        boolean required,
        String dictType,
        boolean multiple,
        String pickerKind) {}
