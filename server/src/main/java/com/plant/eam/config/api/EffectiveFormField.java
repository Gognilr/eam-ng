package com.plant.eam.config.api;

public record EffectiveFormField(
        String fieldKey,
        String label,
        boolean visibleWeb,
        boolean visibleMobile,
        boolean requiredWeb,
        boolean requiredMobile,
        boolean mobileAllowed,
        boolean requiredLocked,
        String defaultSource,
        String helpText,
        int sort) {}
