package com.plant.eam.config.api;

public record ConfigParameterView(
        String code,
        String moduleCode,
        String name,
        String valueType,
        String value,
        String defaultValue,
        String minValue,
        String maxValue,
        String description,
        boolean editable,
        long version) {}
