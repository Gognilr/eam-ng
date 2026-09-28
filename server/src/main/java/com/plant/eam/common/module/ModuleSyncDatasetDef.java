package com.plant.eam.common.module;

import java.util.Set;

/** Mobile synchronization dataset metadata declared by a module. */
public record ModuleSyncDatasetDef(
        String code,
        SyncDatasetKind kind,
        String scopeDescription,
        Set<String> fields,
        Set<String> terminalKinds) {

    public ModuleSyncDatasetDef {
        fields = Set.copyOf(fields);
        terminalKinds = Set.copyOf(terminalKinds);
    }
}
