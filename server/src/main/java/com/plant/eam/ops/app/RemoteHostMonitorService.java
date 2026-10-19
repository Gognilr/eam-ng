package com.plant.eam.ops.app;

import com.plant.eam.audit.api.AuditApi;
import com.plant.eam.audit.api.AuditCommand;
import com.plant.eam.authz.api.PermissionApi;
import com.plant.eam.common.Ids;
import com.plant.eam.config.api.ParamApi;
import com.plant.eam.notify.api.NotifyApi;
import com.plant.eam.notify.api.NotifyCommand;
import com.plant.eam.ops.spi.RemoteHostMonitoringSample;
import com.plant.eam.ops.spi.RemoteHostMonitoringSample.DiskState;
import com.plant.eam.ops.spi.RemoteHostMonitoringSample.TimeState;
import com.plant.eam.ops.spi.RemoteHostMonitoringSource;
import com.plant.eam.ops.spi.RemoteHostMonitoringSource.HostRole;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

/** Q-387：可信跨机观测与本平台周期告警，来源缺失不得复用历史正常数据。 */
@Service
public class RemoteHostMonitorService {
    // Q-416：协议形状/输入预算或已批准配置范围；不是参数默认值。
    private static final int PROTOCOL_PERCENT_MAX = 100;

    private final RemoteHostMonitoringSource source;
    private final JdbcTemplate jdbc;
    private final PermissionApi permissions;
    private final NotifyApi notifications;
    private final AuditApi audit;
    private final ParamApi parameters;
    private final ObjectMapper mapper;
    private final Clock clock;
    private final Ids ids;

    public RemoteHostMonitorService(
            RemoteHostMonitoringSource source,
            JdbcTemplate jdbc,
            PermissionApi permissions,
            NotifyApi notifications,
            AuditApi audit,
            ParamApi parameters,
            ObjectMapper mapper,
            Clock clock,
            Ids ids) {
        this.source = source;
        this.jdbc = jdbc;
        this.permissions = permissions;
        this.notifications = notifications;
        this.audit = audit;
        this.parameters = parameters;
        this.mapper = mapper;
        this.clock = clock;
        this.ids = ids;
    }

    @Transactional
    public void scan() {
        jdbc.queryForObject(
                "select pg_advisory_xact_lock(hashtextextended('ops.remote-host-scan',0))",
                Object.class);
        for (HostRole role : HostRole.values()) updateAlert(role, observe(role));
    }

    @Transactional(readOnly = true)
    public Map<String, Double> metrics() {
        Map<String, Boolean> recorded = new LinkedHashMap<>();
        for (var row :
                jdbc.query(
                        "select code,active,notified from sys.ops_remote_host_alert",
                        (rs, index) ->
                                new Recorded(
                                        rs.getString("code"),
                                        rs.getBoolean("active") && rs.getBoolean("notified")))) {
            recorded.put(row.code(), row.recorded());
        }
        Map<String, Double> result = new LinkedHashMap<>();
        for (HostRole role : HostRole.values()) {
            Observation observation = observe(role);
            String prefix = role == HostRole.BACKUP ? "host.backup." : "host.dmz.";
            boolean timeAvailable = timeAvailable(observation.timeState());
            boolean diskAvailable = diskAvailable(observation.diskState());
            result.put(prefix + "source.available", observation.sample() == null ? 0.0 : 1.0);
            result.put(prefix + "warning", observation.reason() == null ? 0.0 : 1.0);
            result.put(
                    prefix + "notification.recorded",
                    Boolean.TRUE.equals(recorded.get(role.name())) ? 1.0 : 0.0);
            result.put(
                    prefix + "checked.epoch.seconds",
                    (double) observation.checkedAt().toEpochSecond());
            result.put(prefix + "time.status", (double) timeCode(observation.timeState()));
            result.put(prefix + "time.available", timeAvailable ? 1.0 : 0.0);
            result.put(
                    prefix + "time.warning",
                    observation.timeState() == TimeState.WITHIN_LIMIT ? 0.0 : 1.0);
            result.put(prefix + "disk.status", (double) diskCode(observation.diskState()));
            result.put(prefix + "disk.available", diskAvailable ? 1.0 : 0.0);
            result.put(
                    prefix + "disk.warning",
                    observation.diskState() == DiskState.WITHIN_LIMIT ? 0.0 : 1.0);
            var sample = observation.sample();
            if (sample == null) continue;
            result.put(
                    prefix + "published.epoch.seconds",
                    (double) sample.publishedAt().toEpochSecond());
            result.put(
                    prefix + "time.threshold.seconds", sample.timeThresholdSeconds().doubleValue());
            result.put(
                    prefix + "time.observed.epoch.seconds",
                    (double) sample.time().observedAt().toEpochSecond());
            result.put(prefix + "disk.threshold.percent", (double) sample.diskThresholdPercent());
            if (timeAvailable) {
                result.put(prefix + "time.offset.seconds", sample.time().offsetSeconds());
                result.put(prefix + "time.round-trip.seconds", sample.time().roundTripSeconds());
                result.put(
                        prefix + "time.error-estimate.seconds",
                        sample.time().errorEstimateSeconds());
            }
            if (diskAvailable)
                result.put(
                        prefix + "disk.maximum-used.percent",
                        sample.maximumUsedPercent().doubleValue());
        }
        return Map.copyOf(result);
    }

    private Observation observe(HostRole role) {
        try {
            Policy policy = policy();
            int age = positiveInteger(policy.age(), 86400);
            int timeAge = positiveInteger(policy.timeAge(), 300);
            int diskThreshold = positiveInteger(policy.diskThreshold(), 100);
            BigDecimal threshold = new BigDecimal(policy.timeThreshold());
            if (threshold.signum() <= 0
                    || !Double.isFinite(threshold.doubleValue())
                    || threshold.doubleValue() <= 0) throw new IllegalArgumentException();
            var sample = source.sample(role).orElseThrow();
            var now = OffsetDateTime.now(clock);
            validate(role, sample, now);
            if (sample.timeThresholdSeconds().compareTo(threshold) != 0
                    || sample.diskThresholdPercent() != diskThreshold
                    || !policy.equals(policy())) throw new IllegalArgumentException();
            TimeState time = sample.timeState();
            DiskState disk = sample.diskState();
            if (sample.publishedAt().isBefore(now.minusSeconds(age))) {
                time = TimeState.STALE;
                disk = DiskState.STALE;
            } else if (sample.time()
                    .observedAt()
                    .isBefore(sample.publishedAt().minusSeconds(timeAge))) {
                time = TimeState.STALE;
            }
            return new Observation(sample, time, disk, reason(time, disk), now);
        } catch (RuntimeException exception) {
            return new Observation(
                    null,
                    TimeState.UNAVAILABLE,
                    DiskState.UNAVAILABLE,
                    "UNAVAILABLE",
                    OffsetDateTime.now(clock));
        }
    }

    private Policy policy() {
        return new Policy(
                parameters.requiredValue("ops.host.max-age-seconds"),
                parameters.requiredValue("ops.time.max-age-seconds"),
                parameters.requiredValue("ops.time.warn-skew-seconds"),
                parameters.requiredValue("ops.host.disk.warn-percent"));
    }

    private static int positiveInteger(String value, int maximum) {
        if (value == null || !value.matches("[1-9][0-9]{0,4}"))
            throw new IllegalArgumentException();
        int number = Integer.parseInt(value);
        if (number > maximum) throw new IllegalArgumentException();
        return number;
    }

    private static void validate(
            HostRole role, RemoteHostMonitoringSample sample, OffsetDateTime now) {
        if (sample == null
                || !role.name().equals(sample.hostRole())
                || sample.publishedAt() == null
                || sample.publishedAt().isAfter(now)
                || sample.timeState() == null
                || sample.diskState() == null
                || sample.time() == null
                || sample.time().observedAt() == null
                || sample.time().observedAt().isAfter(sample.publishedAt())
                || sample.timeThresholdSeconds() == null
                || sample.timeThresholdSeconds().signum() <= 0
                || !Double.isFinite(sample.timeThresholdSeconds().doubleValue())
                || sample.timeThresholdSeconds().doubleValue() <= 0
                // hardcode-ok: Q-416：100为百分比数学上界，实际告警阈值来自可信采样。
                || sample.diskThresholdPercent() < 1
                || sample.diskThresholdPercent() > PROTOCOL_PERCENT_MAX
                || sample.alarmRequired()
                        != (sample.timeState() != TimeState.WITHIN_LIMIT
                                || sample.diskState() != DiskState.WITHIN_LIMIT))
            throw new IllegalArgumentException();
        var time = sample.time();
        if ("AVAILABLE".equals(time.state())) {
            if (time.offsetSeconds() == null
                    || time.roundTripSeconds() == null
                    || time.errorEstimateSeconds() == null
                    || !Double.isFinite(time.offsetSeconds())
                    || !Double.isFinite(time.roundTripSeconds())
                    || !Double.isFinite(time.errorEstimateSeconds())
                    || time.roundTripSeconds() < 0
                    || time.errorEstimateSeconds() < 0
                    || sample.timeState() == TimeState.UNAVAILABLE)
                throw new IllegalArgumentException();
        } else if (!"UNAVAILABLE".equals(time.state())
                || time.offsetSeconds() != null
                || time.roundTripSeconds() != null
                || time.errorEstimateSeconds() != null
                || timeAvailable(sample.timeState())) throw new IllegalArgumentException();
        var percent = sample.maximumUsedPercent();
        // hardcode-ok: Q-416：100为实测百分比数学上界，非金额或告警阈值。
        if (percent != null
                && (percent.signum() < 0
                        || percent.compareTo(BigDecimal.valueOf(PROTOCOL_PERCENT_MAX)) > 0))
            throw new IllegalArgumentException();
        if (diskAvailable(sample.diskState()) && percent == null
                || sample.diskState() == DiskState.UNAVAILABLE && percent != null)
            throw new IllegalArgumentException();
    }

    private static boolean timeAvailable(TimeState state) {
        return state == TimeState.WITHIN_LIMIT
                || state == TimeState.SKEW
                || state == TimeState.INDETERMINATE;
    }

    private static boolean diskAvailable(DiskState state) {
        return state == DiskState.WITHIN_LIMIT || state == DiskState.CAPACITY_WARNING;
    }

    // hardcode-ok: 显式安全指标协议码，不用ordinal改变客户端协议。
    private static int timeCode(TimeState state) {
        return switch (state) {
            case UNAVAILABLE -> 0;
            case WITHIN_LIMIT -> 1;
            case SKEW -> 2;
            case INDETERMINATE -> 3;
            case STALE -> 4;
        };
    }

    private static int diskCode(DiskState state) {
        return switch (state) {
            case UNAVAILABLE -> 0;
            case WITHIN_LIMIT -> 1;
            case CAPACITY_WARNING -> 2;
            case STALE -> 3;
        };
    }

    private static String reason(TimeState time, DiskState disk) {
        if (time == TimeState.STALE || disk == DiskState.STALE) return "STALE";
        if (time == TimeState.UNAVAILABLE) return "TIME_UNAVAILABLE";
        if (time == TimeState.SKEW) return "TIME_SKEW";
        if (time == TimeState.INDETERMINATE) return "TIME_UNCERTAIN";
        if (disk == DiskState.UNAVAILABLE) return "DISK_UNAVAILABLE";
        if (disk == DiskState.CAPACITY_WARNING) return "DISK_CAPACITY";
        return null;
    }

    private void updateAlert(HostRole role, Observation observation) {
        String code = role.name();
        var now = observation.checkedAt();
        jdbc.update(
                "insert into sys.ops_remote_host_alert(id,created_at,code) values(?,?,?) on conflict(code) do nothing",
                ids.newId(),
                now,
                code);
        var alert =
                jdbc.queryForObject(
                        "select id,active,notified from sys.ops_remote_host_alert where code=? for update",
                        (rs, row) ->
                                new Alert(
                                        rs.getObject("id", UUID.class),
                                        rs.getBoolean("active"),
                                        rs.getBoolean("notified")),
                        code);
        if (observation.reason() == null) {
            if (alert.active()) {
                jdbc.update(
                        "update sys.ops_remote_host_alert set active=false,notified=false,cycle_id=null,reason=null,updated_at=?,version=version+1 where id=?",
                        now,
                        alert.id());
                audit.log(
                        new AuditCommand(
                                "OPERATION",
                                "ops.host.recovered",
                                "ops",
                                null,
                                null,
                                null,
                                null,
                                "独立主机监测告警周期恢复",
                                Map.of("role", code)));
            }
            return;
        }
        if (!alert.active()) {
            jdbc.update(
                    "update sys.ops_remote_host_alert set active=true,notified=false,cycle_id=?,reason=?,updated_at=?,version=version+1 where id=?",
                    ids.newId(),
                    observation.reason(),
                    now,
                    alert.id());
            audit.log(
                    new AuditCommand(
                            "OPERATION",
                            "ops.host.warning",
                            "ops",
                            null,
                            null,
                            null,
                            null,
                            "独立主机监测告警",
                            Map.of("role", code, "reason", observation.reason())));
        } else {
            jdbc.update(
                    "update sys.ops_remote_host_alert set reason=?,updated_at=?,version=version+1 where id=?",
                    observation.reason(),
                    now,
                    alert.id());
            if (alert.notified()) return;
        }
        var recipients = permissions.usersWithPermission("ops:health:view", null);
        if (recipients.isEmpty()) return;
        var notice = OpsNoticeParser.parse(mapper, parameters.requiredValue("ops.host.notice"));
        int recorded = 0;
        for (var recipient : recipients) {
            if (!permissions.has(recipient.id(), "ops:health:view")) continue;
            notifications.publish(
                    new NotifyCommand(
                            recipient.id(),
                            "ops.host.warning",
                            "WARNING",
                            notice.title(),
                            notice.body(),
                            null,
                            null));
            recorded++;
        }
        if (recorded > 0)
            jdbc.update(
                    "update sys.ops_remote_host_alert set notified=true,updated_at=?,version=version+1 where id=?",
                    now,
                    alert.id());
    }

    private record Policy(String age, String timeAge, String timeThreshold, String diskThreshold) {}

    private record Observation(
            RemoteHostMonitoringSample sample,
            TimeState timeState,
            DiskState diskState,
            String reason,
            OffsetDateTime checkedAt) {}

    private record Recorded(String code, boolean recorded) {}

    private record Alert(UUID id, boolean active, boolean notified) {}
}
