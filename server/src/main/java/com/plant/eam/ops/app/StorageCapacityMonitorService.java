package com.plant.eam.ops.app;

import com.plant.eam.audit.api.AuditApi;
import com.plant.eam.audit.api.AuditCommand;
import com.plant.eam.authz.api.PermissionApi;
import com.plant.eam.common.Ids;
import com.plant.eam.common.api.BizException;
import com.plant.eam.config.api.ParamApi;
import com.plant.eam.file.api.FileStorageCapacitySample;
import com.plant.eam.file.api.FileStorageMonitoringApi;
import com.plant.eam.notify.api.NotifyApi;
import com.plant.eam.notify.api.NotifyCommand;
import com.plant.eam.ops.domain.OpsErrors;
import java.math.BigInteger;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

@Service
public class StorageCapacityMonitorService {
    // Q-416：协议形状/输入预算或已批准配置范围；不是参数默认值。
    private static final int PROTOCOL_VOLUME_CODE_LIMIT = 32;
    private static final int PROTOCOL_PERCENT_MAX = 100;

    private final FileStorageMonitoringApi source;
    private final JdbcTemplate jdbc;
    private final PermissionApi permissions;
    private final NotifyApi notifications;
    private final AuditApi audit;
    private final ParamApi parameters;
    private final ObjectMapper mapper;
    private final Clock clock;
    private final Ids ids;

    public StorageCapacityMonitorService(
            FileStorageMonitoringApi source,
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
        // 规格：08第7节 / Q-326；ops不读file表，周期/通知同事务提交。
        jdbc.queryForObject(
                "select pg_advisory_xact_lock(hashtextextended('ops.storage-capacity-scan',0))",
                Object.class);
        var samples = source.sampleCapacity();
        if (samples == null) throw new BizException(OpsErrors.INVALID_CONFIGURATION);
        var now = OffsetDateTime.now(clock);
        Set<String> seen = new HashSet<>();
        for (var sample : samples) {
            validate(sample, now);
            if (!seen.add(sample.code())) throw new BizException(OpsErrors.INVALID_CONFIGURATION);
        }
        updateAlert("SOURCE", samples.isEmpty(), "UNAVAILABLE", now);
        for (var sample : samples) {
            if (sample.state().equals("OFFLINE")) continue;
            boolean unavailable = sample.state().equals("UNAVAILABLE");
            boolean over =
                    !unavailable
                            && BigInteger.valueOf(sample.usedBytes())
                                            .multiply(BigInteger.valueOf(100))
                                            .compareTo(
                                                    BigInteger.valueOf(sample.capacityBytes())
                                                            .multiply(
                                                                    BigInteger.valueOf(
                                                                            sample.warnPercent())))
                                    > 0;
            updateAlert(
                    "VOLUME:" + sample.code(),
                    unavailable || over,
                    unavailable ? "UNAVAILABLE" : "CAPACITY",
                    now);
        }
        // 未返回/离线卷不清历史，不因缺失有效采样而报告恢复。
    }

    private void validate(FileStorageCapacitySample sample, OffsetDateTime now) {
        // hardcode-ok: Q-326/Q-416：卷编码32字符为既有标识形状预算。
        if (sample == null
                || sample.code() == null
                || sample.code().isBlank()
                || sample.code().length() > PROTOCOL_VOLUME_CODE_LIMIT
                || sample.state() == null
                || !Set.of("AVAILABLE", "UNAVAILABLE", "OFFLINE").contains(sample.state())
                || sample.observedAt() == null
                || sample.observedAt().isAfter(now))
            throw new BizException(OpsErrors.INVALID_CONFIGURATION);
        if (sample.state().equals("AVAILABLE")) {
            if (sample.usedBytes() == null
                    || sample.usedBytes() < 0
                    || sample.capacityBytes() == null
                    || sample.capacityBytes() <= 0
                    // hardcode-ok: Q-326/Q-416：100为百分比数学上界，阈值来自卷配置。
                    || sample.warnPercent() == null
                    || sample.warnPercent() < 1
                    || sample.warnPercent() > PROTOCOL_PERCENT_MAX)
                throw new BizException(OpsErrors.INVALID_CONFIGURATION);
        } else if (sample.usedBytes() != null || sample.capacityBytes() != null) {
            throw new BizException(OpsErrors.INVALID_CONFIGURATION);
        }
    }

    private void updateAlert(String code, boolean abnormal, String reason, OffsetDateTime now) {
        jdbc.update(
                "insert into sys.ops_storage_alert(id,created_at,code) values(?,?,?) on conflict(code) do nothing",
                ids.newId(),
                now,
                code);
        var alert =
                jdbc.queryForObject(
                        "select id,active,notified from sys.ops_storage_alert where code=? for update",
                        (rs, row) ->
                                new Alert(
                                        rs.getObject("id", UUID.class),
                                        rs.getBoolean("active"),
                                        rs.getBoolean("notified")),
                        code);
        if (!abnormal) {
            if (alert.active())
                jdbc.update(
                        "update sys.ops_storage_alert set active=false,notified=false,cycle_id=null,reason=null,updated_at=?,version=version+1 where id=?",
                        now,
                        alert.id());
            return;
        }
        if (!alert.active()) {
            jdbc.update(
                    "update sys.ops_storage_alert set active=true,notified=false,cycle_id=?,reason=?,updated_at=?,version=version+1 where id=?",
                    ids.newId(),
                    reason,
                    now,
                    alert.id());
            audit.log(
                    new AuditCommand(
                            "OPERATION",
                            "ops.storage.warning",
                            "ops",
                            null,
                            null,
                            null,
                            null,
                            "存储容量或可信采样告警",
                            Map.of("reason", reason)));
        } else {
            jdbc.update(
                    "update sys.ops_storage_alert set reason=?,updated_at=?,version=version+1 where id=?",
                    reason,
                    now,
                    alert.id());
            if (alert.notified()) return;
        }
        var recipients = permissions.usersWithPermission("ops:health:view", null);
        if (recipients.isEmpty()) return;
        var notice = OpsNoticeParser.parse(mapper, parameters.requiredValue("ops.storage.notice"));
        String title = notice.title(), body = notice.body();
        int recorded = 0;
        for (var recipient : recipients) {
            if (!permissions.has(recipient.id(), "ops:health:view")) continue;
            notifications.publish(
                    new NotifyCommand(
                            recipient.id(),
                            "ops.storage.warning",
                            "WARNING",
                            title,
                            body,
                            null,
                            null));
            recorded++;
        }
        if (recorded > 0)
            jdbc.update(
                    "update sys.ops_storage_alert set notified=true,updated_at=?,version=version+1 where id=?",
                    now,
                    alert.id());
    }

    private record Alert(UUID id, boolean active, boolean notified) {}
}
