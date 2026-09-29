package com.plant.eam.feature.api;

import java.util.List;

public record ModuleImpactView(String moduleCode, List<ModuleImpactItem> items) {
    public ModuleImpactView {
        items = List.copyOf(items);
    }
}
