package com.plant.eam.ops.app;

import com.plant.eam.audit.api.*;
import com.plant.eam.authz.api.PermissionApi;
import com.plant.eam.common.*;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.UserPrincipal;
import com.plant.eam.config.api.ParamApi;
import com.plant.eam.notify.api.*;
import com.plant.eam.ops.api.*;
import com.plant.eam.ops.domain.OpsErrors;
import java.io.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.*;

@Service
public class BackupStatusService {
    private static final int PAGE_LIMIT = 500; // hardcode-ok: 运维列表资源上限
    private static final int STATUS_BYTES = 64 * 1024; // hardcode-ok: Q-197 状态文件技术资源上限
    private final JdbcTemplate jdbc;
    private final ParamApi parameters;
    private final PermissionApi permissions;
    private final NotifyApi notify;
    private final AuditApi audit;
    private final Clock clock;
    private final Ids ids;
    private final ObjectMapper mapper;

    public BackupStatusService(
            JdbcTemplate jdbc,
            ParamApi parameters,
            PermissionApi permissions,
            NotifyApi notify,
            AuditApi audit,
            Clock clock,
            Ids ids,
            ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.parameters = parameters;
        this.permissions = permissions;
        this.notify = notify;
        this.audit = audit;
        this.clock = clock;
        this.ids = ids;
        this.mapper = mapper;
    }

    @Transactional
    public void scan() {
        jdbc.queryForObject(
                "select pg_advisory_xact_lock(hashtextextended('ops.backup-status-scan',0))",
                Object.class);
        String configured = parameters.requiredValue("ops.backup.status-dir");
        if (configured == null || configured.isBlank())
            throw new BizException(OpsErrors.INVALID_CONFIGURATION);
        try {
            Path directory = Path.of(configured).toAbsolutePath().normalize();
            if (Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)
                    && !Files.isSymbolicLink(directory)
                    && directory
                            .toRealPath()
                            .equals(directory.toRealPath(LinkOption.NOFOLLOW_LINKS))) {
                try (var entries = Files.list(directory)) {
                    for (Path entry :
                            entries.filter(
                                            p ->
                                                    p.getFileName()
                                                            .toString()
                                                            .toLowerCase(Locale.ROOT)
                                                            .endsWith(".json"))
                                    .sorted()
                                    .toList()) read(directory, entry);
                }
            }
        } catch (IOException | InvalidPathException ex) {
            /* 状态源不可用不等于备份成功；仍计算告警。 */
        }
        updateAlarm();
    }

    @Transactional(readOnly = true)
    public BackupState state() {
        require("ops:backup:view");
        return currentState();
    }

    @Transactional(readOnly = true)
    public List<BackupRunView> runs(int limit) {
        require("ops:backup:view");
        if (limit < 1 || limit > PAGE_LIMIT)
            throw new BizException(OpsErrors.INVALID_CONFIGURATION); // hardcode-ok: 运维分页资源上限
        return jdbc.query(
                "select * from sys.ops_backup_run order by started_at desc,id desc limit ?",
                (rs, row) ->
                        new BackupRunView(
                                rs.getObject("id", UUID.class),
                                rs.getString("kind"),
                                rs.getObject("started_at", OffsetDateTime.class),
                                rs.getObject("finished_at", OffsetDateTime.class),
                                rs.getString("status"),
                                rs.getObject("size_bytes", Long.class),
                                rs.getString("target"),
                                rs.getString("message"),
                                rs.getString("source_file")),
                limit);
    }

    private void read(Path directory, Path file) {
        try {
            String filename = file.getFileName().toString();
            if (filename.length() > 300 // hardcode-ok: source_file 数据库列长
                    || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)
                    || Files.isSymbolicLink(file)
                    || !file.toRealPath().getParent().equals(directory.toRealPath())
                    || Files.size(file) > STATUS_BYTES) return;
            if (jdbc.queryForObject(
                            "select count(*) from sys.ops_backup_run where source_file=?",
                            Integer.class,
                            filename)
                    > 0) return;
            byte[] bytes;
            try (var input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
                bytes = input.readNBytes(STATUS_BYTES + 1);
            }
            if (bytes.length > STATUS_BYTES) return;
            JsonNode json = mapper.readTree(bytes);
            if (!json.isObject()) return;
            String kind = string(json, "kind"), status = string(json, "status");
            if (!Set.of("DB_FULL", "DB_INCR", "WAL_ARCHIVE", "FILES", "RESTORE_TEST").contains(kind)
                    || !Set.of("OK", "FAILED").contains(status)) return;
            OffsetDateTime started = OffsetDateTime.parse(string(json, "startedAt"));
            OffsetDateTime finished =
                    json.path("finishedAt").isNull() || json.path("finishedAt").isMissingNode()
                            ? null
                            : OffsetDateTime.parse(string(json, "finishedAt"));
            if (finished != null && finished.isBefore(started)
                    || status.equals("OK") && finished == null) return;
            JsonNode size = json.path("sizeBytes");
            Long sizeBytes = null;
            if (!size.isNull() && !size.isMissingNode()) {
                if (!size.isIntegralNumber() || !size.canConvertToLong() || size.asLong() < 0)
                    return;
                sizeBytes = size.asLong();
            }
            String target = json.path("target").isString() ? json.path("target").asString() : null;
            if (target != null && !target.matches("[A-Za-z0-9_.-]{1,128}")) target = null;
            jdbc.update(
                    "insert into sys.ops_backup_run(id,created_at,kind,started_at,finished_at,status,size_bytes,target,message,source_file) values(?,?,?,?,?,?,?,?,?,?) on conflict(source_file) do nothing",
                    ids.newId(),
                    OffsetDateTime.now(clock),
                    kind,
                    started,
                    finished,
                    status,
                    sizeBytes,
                    target,
                    status.equals("OK") ? "备份状态报告成功" : "备份状态报告失败",
                    filename);
        } catch (org.springframework.dao.DataAccessException ex) {
            throw ex;
        } catch (IOException | RuntimeException ex) {
            /* 只忽略非法状态输入，不保存解析异常或原始内容。 */
        }
    }

    private String string(JsonNode json, String key) {
        JsonNode node = json.path(key);
        if (!node.isString()) throw new IllegalArgumentException("备份状态字段类型无效");
        return node.asString();
    }

    private BackupState currentState() {
        int threshold = parameters.requiredInteger("ops.backup.max-age-min");
        if (threshold <= 0) throw new BizException(OpsErrors.INVALID_CONFIGURATION);
        OffsetDateTime now = OffsetDateTime.now(clock);
        OffsetDateTime last =
                jdbc.queryForObject(
                        "select max(finished_at) from sys.ops_backup_run where kind in ('DB_FULL','DB_INCR') and status='OK' and finished_at<=?",
                        (rs, row) -> rs.getObject(1, OffsetDateTime.class),
                        now);
        boolean overdue =
                last == null
                        || Duration.between(last, now).compareTo(Duration.ofMinutes(threshold)) > 0;
        return new BackupState(
                overdue,
                last,
                threshold,
                last == null
                        ? "NO_DATABASE_SUCCESS"
                        : overdue ? "DATABASE_BACKUP_OVERDUE" : "CURRENT");
    }

    private void updateAlarm() {
        var state = currentState();
        OffsetDateTime now = OffsetDateTime.now(clock);
        jdbc.update(
                "insert into sys.ops_backup_alert(id,created_at,code) values(?,?,'DB_BACKUP') on conflict(code) do nothing",
                ids.newId(),
                now);
        var alert =
                jdbc.queryForObject(
                        "select id,active,notified from sys.ops_backup_alert where code='DB_BACKUP' for update",
                        (rs, row) ->
                                new Alert(
                                        rs.getObject("id", UUID.class),
                                        rs.getBoolean("active"),
                                        rs.getBoolean("notified")));
        if (!state.overdue()) {
            if (alert.active())
                jdbc.update(
                        "update sys.ops_backup_alert set active=false,notified=false,cycle_id=null,updated_at=?,version=version+1 where id=?",
                        now,
                        alert.id());
            return;
        }
        if (!alert.active()) {
            jdbc.update(
                    "update sys.ops_backup_alert set active=true,notified=false,cycle_id=?,updated_at=?,version=version+1 where id=?",
                    ids.newId(),
                    now,
                    alert.id());
            audit.log(
                    new AuditCommand(
                            "OPERATION",
                            "ops.backup.overdue",
                            "ops",
                            null,
                            null,
                            null,
                            null,
                            "数据库备份时限告警",
                            Map.of("reason", state.reason())));
        }
        if (alert.active() && alert.notified()) return;
        var recipients = permissions.usersWithPermission("ops:backup:view", null);
        if (recipients.isEmpty()) return;
        var notice = mapper.readTree(parameters.requiredValue("ops.backup.notice"));
        String title = string(notice, "title"), body = string(notice, "body");
        if (title.isBlank()) throw new BizException(OpsErrors.INVALID_CONFIGURATION);
        for (var recipient : recipients)
            notify.publish(
                    new NotifyCommand(
                            recipient.id(),
                            "ops.backup.overdue",
                            "WARNING",
                            title,
                            body,
                            null,
                            null));
        jdbc.update(
                "update sys.ops_backup_alert set notified=true,updated_at=?,version=version+1 where id=?",
                now,
                alert.id());
    }

    private record Alert(UUID id, boolean active, boolean notified) {}

    private UUID require(String permission) {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null
                || !auth.isAuthenticated()
                || !(auth.getPrincipal() instanceof UserPrincipal p))
            throw new BizException(CommonErrors.AUTHENTICATION_REQUIRED);
        if (!permissions.has(p.userId(), permission))
            throw new BizException(OpsErrors.PERMISSION_DENIED);
        return p.userId();
    }
}
