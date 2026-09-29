package com.plant.eam.common.module;

/** A notification event fact, including its rule-condition type and delivery sensitivity. */
public record ModuleNotifyVariableDef(
        String code, RuleFactType type, NotifyVariableSensitivity sensitivity, boolean required) {

    public ModuleNotifyVariableDef(
            String code, RuleFactType type, NotifyVariableSensitivity sensitivity) {
        this(code, type, sensitivity, true);
    }
}
