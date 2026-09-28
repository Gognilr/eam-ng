package com.plant.eam.config.api;

public record FormFieldConfig(
        String fieldKey,
        String label,
        boolean visibleWeb,
        boolean visibleMobile,
        boolean requiredWeb,
        boolean requiredMobile,
        String defaultSource,
        String helpText,
        int sort,
        Long version) {}
