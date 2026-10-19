package com.plant.eam.ops.app;

import com.plant.eam.audit.api.AuditApi;
import com.plant.eam.audit.api.AuditCommand;
import com.plant.eam.authz.api.PermissionApi;
import com.plant.eam.common.Ids;
import com.plant.eam.common.api.BizException;
import com.plant.eam.config.api.ParamApi;
import com.plant.eam.notify.api.NotifyApi;
import com.plant.eam.notify.api.NotifyCommand;
import com.plant.eam.ops.domain.OpsErrors;
import com.plant.eam.ops.spi.TimeOffsetMonitoringSource;
import com.plant.eam.ops.spi.TimeOffsetSample;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

@Service
public class TimeOffsetMonitorService {
    private final TimeOffsetMonitoringSource source;
    private final JdbcTemplate jdbc;
    private final PermissionApi permissions;
    private final NotifyApi notifications;
    private final AuditApi audit;
    private final ParamApi parameters;
    private final ObjectMapper mapper;
    private final Clock clock;
    private final Ids ids;

    public TimeOffsetMonitorService(
            TimeOffsetMonitoringSource source,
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
        // 规格：08第10节 / Q-331；时间观测不用于校时或替代三服务器实际同步。
        jdbc.queryForObject(
                "select pg_advisory_xact_lock(hashtextextended('ops.time-offset-scan',0))",
                Object.class);
        var observation = evaluate();
        updateAlert(
                "LOCAL_APP",
                observation.state() != State.WITHIN_LIMIT,
                observation.state().name(),
                observation.checkedAt());
    }

    @Transactional(readOnly = true)
    public Map<String, Double> metrics() {
        var observation = evaluate();
        var sample = observation.sample();
        boolean available =
                observation.state() != State.UNAVAILABLE && observation.state() != State.STALE;
        boolean recorded =
                Boolean.TRUE.equals(
                        jdbc.queryForObject(
                                "select coalesce(bool_or(active and notified),false) from sys.ops_time_alert where code='LOCAL_APP'",
                                Boolean.class));
        Map<String, Double> result = new LinkedHashMap<>();
        result.put("time.available", available ? 1.0 : 0.0);
        result.put("time.status", (double) observation.state().code);
        result.put("time.warning", observation.state() == State.WITHIN_LIMIT ? 0.0 : 1.0);
        result.put("time.notification.recorded", recorded ? 1.0 : 0.0);
        result.put("time.observed.epoch.seconds", (double) sample.observedAt().toEpochSecond());
        result.put("time.threshold.seconds", observation.threshold().doubleValue());
        if (available) {
            result.put("time.offset.seconds", sample.offsetSeconds());
            result.put("time.round-trip.seconds", sample.roundTripSeconds());
            result.put("time.error-estimate.seconds", sample.errorEstimateSeconds());
        }
        return Map.copyOf(result);
    }

    private Observation evaluate() {
        BigDecimal threshold;
        int maximumAge;
        try {
            threshold = new BigDecimal(parameters.requiredValue("ops.time.warn-skew-seconds"));
            String age = parameters.requiredValue("ops.time.max-age-seconds");
            if (threshold.signum() <= 0
                    || !Double.isFinite(threshold.doubleValue())
                    || threshold.doubleValue() <= 0
                    || age == null
                    || !age.matches("[1-9][0-9]*")) throw new IllegalArgumentException();
            maximumAge = Integer.parseInt(age);
        } catch (IllegalArgumentException | NullPointerException exception) {
            throw new BizException(OpsErrors.INVALID_CONFIGURATION);
        }
        var sample = source.sample();
        var now = OffsetDateTime.now(clock);
        validate(sample, now);
        State state;
        if (now.isAfter(sample.observedAt().plusSeconds(maximumAge))) state = State.STALE;
        else if (sample.state().equals("UNAVAILABLE")) state = State.UNAVAILABLE;
        else {
            var absolute = BigDecimal.valueOf(sample.offsetSeconds()).abs();
            var error = BigDecimal.valueOf(sample.errorEstimateSeconds());
            if (absolute.subtract(error).compareTo(threshold) >= 0) state = State.SKEW;
            else if (absolute.add(error).compareTo(threshold) < 0) state = State.WITHIN_LIMIT;
            else state = State.INDETERMINATE;
        }
        return new Observation(sample, state, threshold, now);
    }

    private void validate(TimeOffsetSample sample, OffsetDateTime now) {
        if (sample == null
                || sample.state() == null
                || !Set.of("AVAILABLE", "UNAVAILABLE").contains(sample.state())
                || sample.observedAt() == null
                || sample.observedAt().isAfter(now))
            throw new BizException(OpsErrors.INVALID_CONFIGURATION);
        if (sample.state().equals("AVAILABLE")) {
            if (sample.offsetSeconds() == null
                    || sample.roundTripSeconds() == null
                    || sample.errorEstimateSeconds() == null
                    || !Double.isFinite(sample.offsetSeconds())
                    || !Double.isFinite(sample.roundTripSeconds())
                    || !Double.isFinite(sample.errorEstimateSeconds())
                    || sample.roundTripSeconds() < 0
                    || sample.errorEstimateSeconds() < 0)
                throw new BizException(OpsErrors.INVALID_CONFIGURATION);
        } else if (sample.offsetSeconds() != null
                || sample.roundTripSeconds() != null
                || sample.errorEstimateSeconds() != null) {
            throw new BizException(OpsErrors.INVALID_CONFIGURATION);
        }
    }

    // hardcode-ok: 固定指标协议码，不是业务阈值；不能以枚举ordinal隐式改变协议。
    private enum State {
        UNAVAILABLE(0),
        WITHIN_LIMIT(1),
        SKEW(2),
        INDETERMINATE(3),
        STALE(4);
        private final int code;

        State(int code) {
            this.code = code;
        }
    }

    private record Observation(
            TimeOffsetSample sample, State state, BigDecimal threshold, OffsetDateTime checkedAt) {}

    private void updateAlert(String code, boolean abnormal, String reason, OffsetDateTime now) {
        jdbc.update(
                "insert into sys.ops_time_alert(id,created_at,code) values(?,?,?) on conflict(code) do nothing",
                ids.newId(),
                now,
                code);
        var alert =
                jdbc.queryForObject(
                        "select id,active,notified from sys.ops_time_alert where code=? for update",
                        (rs, row) ->
                                new Alert(
                                        rs.getObject("id", UUID.class),
                                        rs.getBoolean("active"),
                                        rs.getBoolean("notified")),
                        code);
        if (!abnormal) {
            if (alert.active())
                jdbc.update(
                        "update sys.ops_time_alert set active=false,notified=false,cycle_id=null,reason=null,updated_at=?,version=version+1 where id=?",
                        now,
                        alert.id());
            return;
        }
        if (!alert.active()) {
            jdbc.update(
                    "update sys.ops_time_alert set active=true,notified=false,cycle_id=?,reason=?,updated_at=?,version=version+1 where id=?",
                    ids.newId(),
                    reason,
                    now,
                    alert.id());
            audit.log(
                    new AuditCommand(
                            "OPERATION",
                            "ops.time.warning",
                            "ops",
                            null,
                            null,
                            null,
                            null,
                            "时间偏差或测量质量告警",
                            Map.of("reason", reason)));
        } else {
            jdbc.update(
                    "update sys.ops_time_alert set reason=?,updated_at=?,version=version+1 where id=?",
                    reason,
                    now,
                    alert.id());
            if (alert.notified()) return;
        }
        var recipients = permissions.usersWithPermission("ops:health:view", null);
        if (recipients.isEmpty()) return;
        var notice = OpsNoticeParser.parse(mapper, parameters.requiredValue("ops.time.notice"));
        String title = notice.title(), body = notice.body();
        int recorded = 0;
        for (var recipient : recipients) {
            if (!permissions.has(recipient.id(), "ops:health:view")) continue;
            notifications.publish(
                    new NotifyCommand(
                            recipient.id(),
                            "ops.time.warning",
                            "WARNING",
                            title,
                            body,
                            null,
                            null));
            recorded++;
        }
        if (recorded > 0)
            jdbc.update(
                    "update sys.ops_time_alert set notified=true,updated_at=?,version=version+1 where id=?",
                    now,
                    alert.id());
    }

    private record Alert(UUID id, boolean active, boolean notified) {}
}
