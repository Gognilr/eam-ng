package com.plant.eam.ops.app;

import com.plant.eam.audit.api.AuditApi;
import com.plant.eam.audit.api.AuditCommand;
import com.plant.eam.authz.api.PermissionApi;
import com.plant.eam.common.Ids;
import com.plant.eam.config.api.ParamApi;
import com.plant.eam.notify.api.NotifyApi;
import com.plant.eam.notify.api.NotifyCommand;
import com.plant.eam.ops.infra.WindowsNasStatusReader;
import com.plant.eam.ops.infra.WindowsNasStatusReader.State;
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

@Service
public class NasCapacityMonitorService {
    private final WindowsNasStatusReader source;
    private final JdbcTemplate jdbc;
    private final PermissionApi permissions;
    private final NotifyApi notifications;
    private final AuditApi audit;
    private final ParamApi parameters;
    private final ObjectMapper mapper;
    private final Clock clock;
    private final Ids ids;

    public NasCapacityMonitorService(
            WindowsNasStatusReader source,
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
        // 规格：08第7/10节 / Q-338；只消费当前机保护状态，不直接访问NAS。
        jdbc.queryForObject(
                "select pg_advisory_xact_lock(hashtextextended('ops.nas-capacity-scan',0))",
                Object.class);
        var sample = source.read();
        updateAlert(
                "LOCAL_NAS",
                sample.state() != State.WITHIN_LIMIT,
                sample.state().name(),
                OffsetDateTime.now(clock));
    }

    @Transactional(readOnly = true)
    public Map<String, Double> metrics() {
        var sample = source.read();
        boolean available =
                sample.state() == State.WITHIN_LIMIT || sample.state() == State.CAPACITY_WARNING;
        boolean recorded =
                Boolean.TRUE.equals(
                        jdbc.queryForObject(
                                "select coalesce(bool_or(active and notified),false) from sys.ops_nas_alert where code='LOCAL_NAS'",
                                Boolean.class));
        Map<String, Double> result = new LinkedHashMap<>();
        result.put("nas.available", available ? 1.0 : 0.0);
        result.put("nas.status", (double) sample.state().code());
        result.put("nas.warning", sample.state() == State.WITHIN_LIMIT ? 0.0 : 1.0);
        result.put("nas.notification.recorded", recorded ? 1.0 : 0.0);
        if (sample.observedAt() != null)
            result.put("nas.observed.epoch.seconds", (double) sample.observedAt().toEpochSecond());
        if (sample.thresholdPercent() != null)
            result.put("nas.threshold.percent", sample.thresholdPercent().doubleValue());
        if (available) {
            // MiB为近似显示；精确uint64与比例决策只在可信读取器中完成。
            result.put(
                    "nas.capacity.mib",
                    new BigDecimal(sample.capacityBytes())
                            .divide(BigDecimal.valueOf(1048576))
                            .doubleValue());
            result.put(
                    "nas.free.mib",
                    new BigDecimal(sample.freeBytes())
                            .divide(BigDecimal.valueOf(1048576))
                            .doubleValue());
            result.put(
                    "nas.used.mib",
                    new BigDecimal(sample.usedBytes())
                            .divide(BigDecimal.valueOf(1048576))
                            .doubleValue());
            result.put("nas.used.percent", sample.usedPercent().doubleValue());
        }
        return Map.copyOf(result);
    }

    private void updateAlert(String code, boolean abnormal, String reason, OffsetDateTime now) {
        jdbc.update(
                "insert into sys.ops_nas_alert(id,created_at,code) values(?,?,?) on conflict(code) do nothing",
                ids.newId(),
                now,
                code);
        var alert =
                jdbc.queryForObject(
                        "select id,active,notified from sys.ops_nas_alert where code=? for update",
                        (rs, row) ->
                                new Alert(
                                        rs.getObject("id", UUID.class),
                                        rs.getBoolean("active"),
                                        rs.getBoolean("notified")),
                        code);
        if (!abnormal) {
            if (alert.active())
                jdbc.update(
                        "update sys.ops_nas_alert set active=false,notified=false,cycle_id=null,reason=null,updated_at=?,version=version+1 where id=?",
                        now,
                        alert.id());
            return;
        }
        if (!alert.active()) {
            jdbc.update(
                    "update sys.ops_nas_alert set active=true,notified=false,cycle_id=?,reason=?,updated_at=?,version=version+1 where id=?",
                    ids.newId(),
                    reason,
                    now,
                    alert.id());
            audit.log(
                    new AuditCommand(
                            "OPERATION",
                            "ops.nas.warning",
                            "ops",
                            null,
                            null,
                            null,
                            null,
                            "NAS容量状态告警",
                            Map.of("reason", reason)));
        } else {
            jdbc.update(
                    "update sys.ops_nas_alert set reason=?,updated_at=?,version=version+1 where id=?",
                    reason,
                    now,
                    alert.id());
            if (alert.notified()) return;
        }
        var recipients = permissions.usersWithPermission("ops:health:view", null);
        if (recipients.isEmpty()) return;
        var notice = OpsNoticeParser.parse(mapper, parameters.requiredValue("ops.nas.notice"));
        String title = notice.title(), body = notice.body();
        int recorded = 0;
        for (var recipient : recipients) {
            if (!permissions.has(recipient.id(), "ops:health:view")) continue;
            notifications.publish(
                    new NotifyCommand(
                            recipient.id(), "ops.nas.warning", "WARNING", title, body, null, null));
            recorded++;
        }
        if (recorded > 0)
            jdbc.update(
                    "update sys.ops_nas_alert set notified=true,updated_at=?,version=version+1 where id=?",
                    now,
                    alert.id());
    }

    private record Alert(UUID id, boolean active, boolean notified) {}
}
