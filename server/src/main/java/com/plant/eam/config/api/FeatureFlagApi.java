package com.plant.eam.config.api;

public interface FeatureFlagApi {
    boolean enabled(String code);
}
