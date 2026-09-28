package com.plant.eam.config.api;

public record FeatureFlagView(
        String code,
        String moduleCode,
        String name,
        boolean enabled,
        String description,
        long version) {}
