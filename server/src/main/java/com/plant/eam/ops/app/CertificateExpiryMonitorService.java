package com.plant.eam.ops.app;

import com.plant.eam.audit.api.AuditApi;
import com.plant.eam.audit.api.AuditCommand;
import com.plant.eam.authz.api.PermissionApi;
import com.plant.eam.common.Ids;
import com.plant.eam.common.api.BizException;
import com.plant.eam.config.api.ParamApi;
import com.plant.eam.iam.api.CertificateExpiryMonitoringApi;
import com.plant.eam.iam.api.CertificateExpirySample;
import com.plant.eam.notify.api.NotifyApi;
import com.plant.eam.notify.api.NotifyCommand;
import com.plant.eam.ops.domain.OpsErrors;
import com.plant.eam.ops.spi.ServerCertificateMonitoringSource;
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
public class CertificateExpiryMonitorService {
    private final ServerCertificateMonitoringSource servers;
    private final CertificateExpiryMonitoringApi authority;
    private final JdbcTemplate jdbc;
    private final PermissionApi permissions;
    private final NotifyApi notifications;
    private final AuditApi audit;
    private final ParamApi parameters;
    private final ObjectMapper mapper;
    private final Clock clock;
    private final Ids ids;

    public CertificateExpiryMonitorService(
            ServerCertificateMonitoringSource servers,
            CertificateExpiryMonitoringApi authority,
            JdbcTemplate jdbc,
            PermissionApi permissions,
            NotifyApi notifications,
            AuditApi audit,
            ParamApi parameters,
            ObjectMapper mapper,
            Clock clock,
            Ids ids) {
        this.servers = servers;
        this.authority = authority;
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
        // 规格：08第7节 / Q-328；完整四来源和阈值合法后才更新，不读取IAM表。
        jdbc.queryForObject(
                "select pg_advisory_xact_lock(hashtextextended('ops.certificate-expiry-scan',0))",
                Object.class);
        int days = warningDays();
        var samples = currentSamples();
        var now = OffsetDateTime.now(clock);
        var cutoff = now.plusDays(days);
        for (var sample : samples.values()) validate(sample, now);
        for (var entry : samples.entrySet()) {
            var sample = entry.getValue();
            boolean unavailable = sample.state().equals("UNAVAILABLE");
            boolean expires = !unavailable && !sample.notAfter().isAfter(cutoff);
            updateAlert(
                    entry.getKey(),
                    unavailable || expires,
                    unavailable ? "UNAVAILABLE" : "EXPIRY",
                    now);
        }
    }

    @Transactional(readOnly = true)
    public Map<String, Double> metrics() {
        // 规格：P4 7 / Q-329；只读公有采样与ops周期，不投递、不触发每日scan。
        int days = warningDays();
        var samples = currentSamples();
        var now = OffsetDateTime.now(clock);
        var cutoff = now.plusDays(days);
        for (var sample : samples.values()) validate(sample, now);
        var recorded =
                jdbc.query(
                        "select code from sys.ops_certificate_alert where active and notified",
                        (rs, row) -> rs.getString("code"));
        Map<String, Double> result = new LinkedHashMap<>();
        for (var entry : samples.entrySet()) {
            var sample = entry.getValue();
            boolean available = sample.state().equals("AVAILABLE");
            String prefix = "certificate." + entry.getKey() + ".";
            result.put(prefix + "available", available ? 1.0 : 0.0);
            result.put(
                    prefix + "warning",
                    !available || !sample.notAfter().isAfter(cutoff) ? 1.0 : 0.0);
            result.put(
                    prefix + "notification.recorded",
                    recorded.contains(entry.getKey()) ? 1.0 : 0.0);
            result.put(
                    prefix + "observed.epoch.seconds",
                    (double) sample.observedAt().toEpochSecond());
            if (available) {
                result.put(
                        prefix + "not-after.epoch.seconds",
                        (double) sample.notAfter().toEpochSecond());
                // hardcode-ok: 86400是指标单位秒/天，不是业务预警阈值。
                result.put(
                        prefix + "remaining.days",
                        java.time.Duration.between(now, sample.notAfter()).toSeconds() / 86400.0);
            }
        }
        return Map.copyOf(result);
    }

    private int warningDays() {
        String configured = parameters.requiredValue("ops.certificate.warn-before-days");
        try {
            if (configured == null || !configured.matches("[1-9][0-9]*"))
                throw new IllegalArgumentException();
            return Integer.parseInt(configured);
        } catch (IllegalArgumentException exception) {
            throw new BizException(OpsErrors.INVALID_CONFIGURATION);
        }
    }

    private Map<String, CertificateExpirySample> currentSamples() {
        var serverSamples = servers.samples();
        if (serverSamples == null
                || !serverSamples
                        .keySet()
                        .equals(Set.of("APP_HTTPS", "INTERNAL_PROXY", "DMZ_PROXY")))
            throw new BizException(OpsErrors.INVALID_CONFIGURATION);
        Map<String, CertificateExpirySample> samples = new LinkedHashMap<>(serverSamples);
        samples.put("INTERMEDIATE_CA", authority.activeIntermediate());
        return samples;
    }

    private void validate(CertificateExpirySample sample, OffsetDateTime now) {
        if (sample == null
                || sample.state() == null
                || !Set.of("AVAILABLE", "UNAVAILABLE").contains(sample.state())
                || sample.observedAt() == null
                || sample.observedAt().isAfter(now))
            throw new BizException(OpsErrors.INVALID_CONFIGURATION);
        if (sample.state().equals("AVAILABLE")) {
            if (sample.notBefore() == null
                    || sample.notAfter() == null
                    || !sample.notBefore().isBefore(sample.notAfter())
                    || sample.notBefore().isAfter(sample.observedAt()))
                throw new BizException(OpsErrors.INVALID_CONFIGURATION);
        } else if (sample.notBefore() != null || sample.notAfter() != null) {
            throw new BizException(OpsErrors.INVALID_CONFIGURATION);
        }
    }

    private void updateAlert(String code, boolean abnormal, String reason, OffsetDateTime now) {
        jdbc.update(
                "insert into sys.ops_certificate_alert(id,created_at,code) values(?,?,?) on conflict(code) do nothing",
                ids.newId(),
                now,
                code);
        var alert =
                jdbc.queryForObject(
                        "select id,active,notified from sys.ops_certificate_alert where code=? for update",
                        (rs, row) ->
                                new Alert(
                                        rs.getObject("id", UUID.class),
                                        rs.getBoolean("active"),
                                        rs.getBoolean("notified")),
                        code);
        if (!abnormal) {
            if (alert.active())
                jdbc.update(
                        "update sys.ops_certificate_alert set active=false,notified=false,cycle_id=null,reason=null,updated_at=?,version=version+1 where id=?",
                        now,
                        alert.id());
            return;
        }
        if (!alert.active()) {
            jdbc.update(
                    "update sys.ops_certificate_alert set active=true,notified=false,cycle_id=?,reason=?,updated_at=?,version=version+1 where id=?",
                    ids.newId(),
                    reason,
                    now,
                    alert.id());
            audit.log(
                    new AuditCommand(
                            "OPERATION",
                            "ops.certificate.warning",
                            "ops",
                            null,
                            null,
                            null,
                            null,
                            "证书到期或可信采样告警",
                            Map.of("reason", reason)));
        } else {
            jdbc.update(
                    "update sys.ops_certificate_alert set reason=?,updated_at=?,version=version+1 where id=?",
                    reason,
                    now,
                    alert.id());
            if (alert.notified()) return;
        }
        var recipients = permissions.usersWithPermission("ops:health:view", null);
        if (recipients.isEmpty()) return;
        var notice =
                OpsNoticeParser.parse(mapper, parameters.requiredValue("ops.certificate.notice"));
        String title = notice.title(), body = notice.body();
        int recorded = 0;
        for (var recipient : recipients) {
            if (!permissions.has(recipient.id(), "ops:health:view")) continue;
            notifications.publish(
                    new NotifyCommand(
                            recipient.id(),
                            "ops.certificate.warning",
                            "WARNING",
                            title,
                            body,
                            null,
                            null));
            recorded++;
        }
        if (recorded > 0)
            jdbc.update(
                    "update sys.ops_certificate_alert set notified=true,updated_at=?,version=version+1 where id=?",
                    now,
                    alert.id());
    }

    private record Alert(UUID id, boolean active, boolean notified) {}
}
