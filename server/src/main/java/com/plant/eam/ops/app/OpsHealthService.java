package com.plant.eam.ops.app;

import com.plant.eam.authz.api.PermissionApi;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.UserPrincipal;
import com.plant.eam.feature.api.FeatureOperationsApi;
import com.plant.eam.file.api.FileOperationsApi;
import com.plant.eam.integration.api.IntegrationOperationsApi;
import com.plant.eam.ops.api.OpsHealthView;
import com.plant.eam.ops.domain.OpsErrors;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tag;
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
    private final CertificateExpiryMonitorService certificates;
    private final TimeOffsetMonitorService time;
    private final NasCapacityMonitorService nas;
    private final RemoteHostMonitorService remoteHosts;

    public OpsHealthService(
            PermissionApi permissions,
            HealthEndpoint health,
            MeterRegistry meters,
            FileOperationsApi files,
            IntegrationOperationsApi integrations,
            FeatureOperationsApi features,
            Clock clock,
            CertificateExpiryMonitorService certificates,
            TimeOffsetMonitorService time,
            NasCapacityMonitorService nas,
            RemoteHostMonitorService remoteHosts) {
        this.permissions = permissions;
        this.health = health;
        this.meters = meters;
        this.files = files;
        this.integrations = integrations;
        this.features = features;
        this.clock = clock;
        this.certificates = certificates;
        this.time = time;
        this.nas = nas;
        this.remoteHosts = remoteHosts;
    }

    public OpsHealthView health() {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null
                || !auth.isAuthenticated()
                || !(auth.getPrincipal() instanceof UserPrincipal actor))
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
        metrics.putAll(diskMetrics());
        metrics.putAll(certificates.metrics());
        metrics.putAll(time.metrics());
        metrics.putAll(nas.metrics());
        metrics.putAll(remoteHosts.metrics());
        var snapshot =
                new OpsHealthView(
                        health.health().getStatus().getCode(),
                        OffsetDateTime.now(clock),
                        Map.copyOf(metrics),
                        files.stats(),
                        integrations.operationalStates(),
                        features.operationalStates(),
                        false);
        if (!permissions.has(actor.userId(), "ops:health:view"))
            throw new BizException(OpsErrors.PERMISSION_DENIED);
        return snapshot;
    }

    private Map<String, Double> diskMetrics() {
        // 规格：P4 7.1 / Q-325；不同path/维度不可相加，完整标签配对且不输出路径。
        var free = meters.find("disk.free").gauges();
        var total = meters.find("disk.total").gauges();
        // hardcode-ok: Q-416：128为指标集合资源预算，非磁盘告警阈值。
        if (free.size() > 128 || total.size() > 128) return Map.of(); // 技术资源预算，非业务阈值。
        Map<List<Tag>, Gauge> freeByTags = new HashMap<>();
        Map<List<Tag>, Gauge> totalByTags = new HashMap<>();
        Set<List<Tag>> ambiguous = new HashSet<>();
        for (var gauge : free) collectDiskGauge(gauge, freeByTags, ambiguous);
        for (var gauge : total) collectDiskGauge(gauge, totalByTags, ambiguous);
        var samples = new ArrayList<DiskSample>();
        for (var entry : totalByTags.entrySet()) {
            var tags = entry.getKey();
            var available = freeByTags.get(tags);
            if (ambiguous.contains(tags) || available == null) continue;
            try {
                double capacity = entry.getValue().value();
                double usable = available.value();
                if (!Double.isFinite(capacity)
                        || !Double.isFinite(usable)
                        || capacity <= 0
                        || usable < 0
                        || usable > capacity) continue;
                String path = entry.getValue().getId().getTag("path");
                samples.add(new DiskSample(path, tags, capacity, usable));
            } catch (RuntimeException ex) {
                // 异常指标留空，不回显路径或异常正文，也不伪造零值。
            }
        }
        samples.sort(
                Comparator.comparing(DiskSample::path)
                        .thenComparing(
                                (left, right) -> compareDiskTags(left.tags(), right.tags())));
        Map<String, Double> result = new LinkedHashMap<>();
        int point = 0;
        for (var sample : samples) {
            String prefix = "disk." + (++point) + ".";
            double used = sample.capacity() - sample.usable();
            result.put(prefix + "free.bytes", sample.usable());
            result.put(prefix + "total.bytes", sample.capacity());
            result.put(prefix + "used.bytes", used);
            result.put(prefix + "used.percent", used / sample.capacity() * 100);
        }
        return result;
    }

    private static void collectDiskGauge(
            Gauge gauge, Map<List<Tag>, Gauge> destination, Set<List<Tag>> ambiguous) {
        String path = gauge.getId().getTag("path");
        if (path == null || path.isBlank()) return;
        var tags =
                gauge.getId().getTags().stream()
                        .sorted(Comparator.comparing(Tag::getKey).thenComparing(Tag::getValue))
                        .toList();
        if (destination.putIfAbsent(tags, gauge) != null) ambiguous.add(tags);
    }

    private static int compareDiskTags(List<Tag> left, List<Tag> right) {
        for (int index = 0; index < Math.min(left.size(), right.size()); index++) {
            int order = left.get(index).getKey().compareTo(right.get(index).getKey());
            if (order != 0) return order;
            order = left.get(index).getValue().compareTo(right.get(index).getValue());
            if (order != 0) return order;
        }
        return Integer.compare(left.size(), right.size());
    }

    private record DiskSample(String path, List<Tag> tags, double capacity, double usable) {}
}
