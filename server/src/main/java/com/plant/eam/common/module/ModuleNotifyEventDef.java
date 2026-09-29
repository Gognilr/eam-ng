package com.plant.eam.common.module;

import java.util.List;

/** Notification event metadata declared by a module. */
public record ModuleNotifyEventDef(
        String code,
        NotifyCategory category,
        List<ModuleNotifyVariableDef> variables,
        String docType,
        boolean dueEvent,
        List<String> handlesEventCodes) {

    public ModuleNotifyEventDef {
        variables = List.copyOf(variables);
        handlesEventCodes = handlesEventCodes == null ? List.of() : List.copyOf(handlesEventCodes);
    }

    public ModuleNotifyEventDef(
            String code,
            NotifyCategory category,
            List<ModuleNotifyVariableDef> variables,
            String docType,
            boolean dueEvent) {
        this(code, category, variables, docType, dueEvent, List.of());
    }
}
