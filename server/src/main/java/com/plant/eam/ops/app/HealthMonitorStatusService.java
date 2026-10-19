package com.plant.eam.ops.app;

import com.plant.eam.audit.api.AuditApi;
import com.plant.eam.audit.api.AuditCommand;
import com.plant.eam.authz.api.PermissionApi;
import com.plant.eam.common.Ids;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.UserPrincipal;
import com.plant.eam.config.api.ParamApi;
import com.plant.eam.notify.api.NotifyApi;
import com.plant.eam.notify.api.NotifyCommand;
import com.plant.eam.ops.api.HealthMonitorView;
import com.plant.eam.ops.domain.OpsErrors;
import com.plant.eam.ops.infra.WindowsHealthStatusReader;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.JsonToken;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Service
public class HealthMonitorStatusService {
    // Q-416：协议形状/输入预算或已批准配置范围；不是参数默认值。
    private static final int PROTOCOL_NOTICE_FIELD_COUNT = 2;

    private static final JsonFactory STRICT_JSON =
            JsonFactory.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build();
    private static final int NOTICE_BYTES = 65536; // hardcode-ok: Q-340 通知JSON技术预算
    private final WindowsHealthStatusReader source;
    private final JdbcTemplate jdbc;
    private final PermissionApi permissions;
    private final NotifyApi notifications;
    private final AuditApi audit;
    private final ParamApi parameters;
    private final ObjectMapper mapper;
    private final Clock clock;
    private final Ids ids;

    public HealthMonitorStatusService(
            WindowsHealthStatusReader source,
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

    @Transactional(readOnly = true)
    public HealthMonitorView state() {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null
                || !auth.isAuthenticated()
                || !(auth.getPrincipal() instanceof UserPrincipal actor)
                || !permissions.has(actor.userId(), "ops:health:view"))
            throw new BizException(OpsErrors.PERMISSION_DENIED);
        var state = source.read();
        boolean recorded =
                Boolean.TRUE.equals(
                        jdbc.queryForObject(
                                "select coalesce(bool_or(active and notified),false) from sys.ops_health_alert where code='LOCAL_HEALTH'",
                                Boolean.class));
        var current = SecurityContextHolder.getContext().getAuthentication();
        if (current == null
                || !current.isAuthenticated()
                || !(current.getPrincipal() instanceof UserPrincipal currentActor)
                || !actor.userId().equals(currentActor.userId())
                || !permissions.has(actor.userId(), "ops:health:view"))
            throw new BizException(OpsErrors.PERMISSION_DENIED);
        return new HealthMonitorView(
                state.status(),
                state.observedAt(),
                state.consecutiveFailures(),
                state.restartAttempted(),
                state.restartSucceeded(),
                state.restartBlocked(),
                state.alarmRequired(),
                recorded);
    }

    @Transactional
    public void scan() {
        // 规格：Q-284；只写ops自有告警周期，站内通知与周期标记在同一事务提交。
        jdbc.queryForObject(
                "select pg_advisory_xact_lock(hashtextextended('ops.health-status-scan',0))",
                Object.class);
        var now = OffsetDateTime.now(clock);
        jdbc.update(
                "insert into sys.ops_health_alert(id,created_at,code) values(?,?,'LOCAL_HEALTH') on conflict(code) do nothing",
                ids.newId(),
                now);
        var alert =
                jdbc.queryForObject(
                        "select id,active,notified from sys.ops_health_alert where code='LOCAL_HEALTH' for update",
                        (rs, row) ->
                                new Alert(
                                        rs.getObject("id", UUID.class),
                                        rs.getBoolean("active"),
                                        rs.getBoolean("notified")));
        var state = source.read();
        if (state.status().equals("SKIPPED_MAINTENANCE")) return;
        if (state.status().equals("UP") && !state.alarmRequired() && !state.restartBlocked()) {
            if (alert.active())
                jdbc.update(
                        "update sys.ops_health_alert set active=false,notified=false,cycle_id=null,updated_at=?,version=version+1 where id=?",
                        now,
                        alert.id());
            return;
        }
        if (!alert.active()) {
            jdbc.update(
                    "update sys.ops_health_alert set active=true,notified=false,cycle_id=?,updated_at=?,version=version+1 where id=?",
                    ids.newId(),
                    now,
                    alert.id());
            audit.log(
                    new AuditCommand(
                            "OPERATION",
                            "ops.health.failed",
                            "ops",
                            null,
                            null,
                            null,
                            null,
                            "本机健康状态告警",
                            Map.of("status", state.status())));
        }
        if (alert.active() && alert.notified()) return;
        var recipients = permissions.usersWithPermission("ops:health:view", null);
        if (recipients.isEmpty()) return;
        var notice = readNotice();
        String title = notice.path("title").asString(), body = notice.path("body").asString();
        // hardcode-ok: Q-416：公告title200/body4000为输入长度预算，内容来自ParamApi。
        if (title.isBlank() || title.length() > 200 || body.isBlank() || body.length() > 4000)
            throw new BizException(OpsErrors.INVALID_CONFIGURATION);
        int recorded = 0;
        for (var recipient : recipients) {
            if (!permissions.has(recipient.id(), "ops:health:view")) continue;
            notifications.publish(
                    new NotifyCommand(
                            recipient.id(),
                            "ops.health.failed",
                            "WARNING",
                            title,
                            body,
                            null,
                            null));
            recorded++;
        }
        if (recorded == 0) return;
        jdbc.update(
                "update sys.ops_health_alert set notified=true,updated_at=?,version=version+1 where id=?",
                now,
                alert.id());
    }

    private JsonNode readNotice() {
        try {
            String configured = parameters.requiredValue("ops.health.notice");
            if (configured == null || configured.length() > NOTICE_BYTES)
                throw new IllegalArgumentException();
            byte[] bytes = configured.getBytes(StandardCharsets.UTF_8);
            if (bytes.length == 0 || bytes.length > NOTICE_BYTES)
                throw new IllegalArgumentException();
            try (var parser = STRICT_JSON.createParser(bytes)) {
                if (parser.nextToken() != JsonToken.START_OBJECT)
                    throw new IllegalArgumentException();
                parser.skipChildren();
                if (parser.nextToken() != null) throw new IllegalArgumentException();
            }
            var notice = mapper.readTree(bytes);
            // hardcode-ok: Q-416：公告协议恰好title/body两字段。
            if (notice == null
                    || !notice.isObject()
                    || notice.size() != PROTOCOL_NOTICE_FIELD_COUNT
                    || !notice.path("title").isString()
                    || !notice.path("body").isString()) throw new IllegalArgumentException();
            return notice;
        } catch (RuntimeException exception) {
            throw new BizException(OpsErrors.INVALID_CONFIGURATION);
        }
    }

    private record Alert(UUID id, boolean active, boolean notified) {}
}
