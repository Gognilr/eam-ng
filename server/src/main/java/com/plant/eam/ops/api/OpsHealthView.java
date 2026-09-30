package com.plant.eam.ops.api;

import com.plant.eam.feature.api.FeatureOperationsApi;
import com.plant.eam.file.api.FileStorageStatsView;
import com.plant.eam.integration.api.IntegrationOperationsApi;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;

public record OpsHealthView(
        String status,
        OffsetDateTime observedAt,
        Map<String, Double> metrics,
        FileStorageStatsView storage,
        List<IntegrationOperationsApi.State> integrations,
        List<FeatureOperationsApi.State> modules,
        boolean terminalsAvailable) {}
