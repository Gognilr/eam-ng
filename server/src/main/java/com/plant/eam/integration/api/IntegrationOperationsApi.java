package com.plant.eam.integration.api;

import java.time.OffsetDateTime;
import java.util.List;

public interface IntegrationOperationsApi {
    List<State> operationalStates();

    @io.swagger.v3.oas.annotations.media.Schema(name = "IntegrationOperationalState")
    record State(
            String code,
            String name,
            boolean enabled,
            String status,
            int consecutiveFailures,
            OffsetDateTime lastSuccessAt,
            OffsetDateTime lastFailureAt) {}
}
