package com.plant.eam.config.api;

import java.util.List;

public record FormFieldDef(
        String key,
        String label,
        boolean required,
        boolean mobileAllowed,
        boolean requiredLocked,
        List<String> defaultSources) {
    public FormFieldDef {
        defaultSources = List.copyOf(defaultSources);
    }
}
