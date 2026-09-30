package com.plant.eam.feature.api;

import java.util.List;

public interface FeatureOperationsApi {
    List<State> operationalStates();

    @io.swagger.v3.oas.annotations.media.Schema(name = "FeatureOperationalState")
    record State(String code, String name, boolean toggleable, boolean enabled) {}
}
