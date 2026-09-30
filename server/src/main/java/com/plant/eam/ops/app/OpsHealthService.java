package com.plant.eam.ops.app;

import com.plant.eam.authz.api.PermissionApi;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.UserPrincipal;
import com.plant.eam.feature.api.FeatureOperationsApi;
import com.plant.eam.file.api.FileOperationsApi;
import com.plant.eam.integration.api.IntegrationOperationsApi;
import com.plant.eam.ops.api.OpsHealthView;
import com.plant.eam.ops.domain.OpsErrors;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.*;
import java.util.*;
import org.springframework.boot.health.actuate.endpoint.HealthEndpoint;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;

@Service
public class OpsHealthService {
    private final PermissionApi permissions;
    private final HealthEndpoint health;
    private final MeterRegistry meters;
    private final FileOperationsApi files;
    private final IntegrationOperationsApi integrations;
    private final FeatureOperationsApi features;
    private final Clock clock;

    public OpsHealthService(
            PermissionApi permissions,
            HealthEndpoint health,
            MeterRegistry meters,
            FileOperationsApi files,
            IntegrationOperationsApi integrations,
            FeatureOperationsApi features,
            Clock clock) {
        this.permissions = permissions;
        this.health = health;
        this.meters = meters;
        this.files = files;
        this.integrations = integrations;
        this.features = features;
        this.clock = clock;
    }

    public OpsHealthView health() {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !(auth.getPrincipal() instanceof UserPrincipal actor))
            throw new BizException(OpsErrors.PERMISSION_DENIED);
        if (!permissions.has(actor.userId(), "ops:health:view"))
            throw new BizException(OpsErrors.PERMISSION_DENIED);
        Map<String, Double> metrics = new LinkedHashMap<>();
        for (String name :
                List.of(
                        "jvm.memory.used",
                        "jvm.memory.max",
                        "jdbc.connections.active",
                        "jdbc.connections.max",
                        "hikaricp.connections.active",
                        "hikaricp.connections.pending")) {
            var gauges = meters.find(name).gauges();
            if (!gauges.isEmpty()) {
                double value =
                        gauges.stream().mapToDouble(g -> g.value()).filter(Double::isFinite).sum();
                metrics.put(name, value);
            }
        }
        var requests = meters.find("http.server.requests").timers();
        if (!requests.isEmpty()) {
            metrics.put(
                    "http.server.requests.count",
                    requests.stream().mapToDouble(t -> t.count()).sum());
            metrics.put(
                    "http.server.requests.max.seconds",
                    requests.stream()
                            .mapToDouble(t -> t.max(java.util.concurrent.TimeUnit.SECONDS))
                            .max()
                            .orElse(0));
        }
        return new OpsHealthView(
                health.health().getStatus().getCode(),
                OffsetDateTime.now(clock),
                Map.copyOf(metrics),
                files.stats(),
                integrations.operationalStates(),
                features.operationalStates(),
                false);
    }
}
