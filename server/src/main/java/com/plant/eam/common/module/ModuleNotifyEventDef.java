package com.plant.eam.common.module;

import java.util.List;

/** Notification event metadata declared by a module. */
public record ModuleNotifyEventDef(
        String code,
        NotifyCategory category,
        List<ModuleNotifyVariableDef> variables,
        String docType,
        boolean dueEvent) {

    public ModuleNotifyEventDef {
        variables = List.copyOf(variables);
    }
}
