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
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.JsonToken;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.*;

@Service
public class BackupStatusService {
    // Q-416：协议形状/输入预算或已批准配置范围；不是参数默认值。
    private static final int PROTOCOL_NOTICE_FIELD_COUNT = 2;

    private static final int PAGE_LIMIT = 500; // hardcode-ok: 运维列表资源上限
    private static final int STATUS_BYTES = 64 * 1024; // hardcode-ok: Q-197 状态文件技术资源上限
    private static final int DIRECTORY_ENTRIES = 100000; // hardcode-ok: Q-339 一级目录盘点技术预算
    private static final Set<String> STATUS_FIELDS =
            Set.of(
                    "kind",
                    "startedAt",
                    "finishedAt",
                    "status",
                    "sizeBytes",
                    "target",
                    "message",
                    "plannedDay",
                    "runId",
                    "backupId",
                    "verification",
                    "backupManifestSha256",
                    "fileScope",
                    "restoreProof");
    private static final ZoneId PLANT_ZONE = ZoneId.of("Asia/Shanghai");
    private static final java.time.format.DateTimeFormatter BACKUP_ID =
            java.time.format.DateTimeFormatter.ofPattern("uuuuMMdd-HHmm'-full'", Locale.ROOT)
                    .withResolverStyle(java.time.format.ResolverStyle.STRICT);
    private static final JsonFactory STRICT_JSON =
            JsonFactory.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build();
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
            if (ordinaryDirectory(directory)) {
                // 先完成有界盘点，超预算/中断不把半份目录作为本轮完整来源。
                List<Path> candidates = new ArrayList<>();
                try (var entries = Files.newDirectoryStream(directory)) {
                    int count = 0;
                    for (Path entry : entries) {
                        if (++count > DIRECTORY_ENTRIES) throw new IOException("备份状态目录超过技术预算");
                        if (entry.getFileName()
                                .toString()
                                .toLowerCase(Locale.ROOT)
                                .endsWith(".json")) candidates.add(entry);
                    }
                }
                if (ordinaryDirectory(directory)) {
                    candidates.sort(Comparator.naturalOrder());
                    for (Path entry : candidates) read(directory, entry);
                }
            }
        } catch (IOException | InvalidPathException | DirectoryIteratorException ex) {
            /* 状态源不可用不等于备份成功；仍计算告警。 */
        }
        updateAlarm();
    }

    @Transactional(readOnly = true)
    public BackupState state() {
        UUID actor = require("ops:backup:view");
        var result = currentState();
        requireSameActor(actor, "ops:backup:view");
        return result;
    }

    @Transactional(readOnly = true)
    public List<BackupRunView> runs(int limit) {
        UUID actor = require("ops:backup:view");
        if (limit < 1 || limit > PAGE_LIMIT)
            throw new BizException(OpsErrors.INVALID_CONFIGURATION); // hardcode-ok: 运维分页资源上限
        var result =
                jdbc.query(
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
                                        rs.getString("source_file"),
                                        rs.getObject("planned_day", LocalDate.class),
                                        rs.getObject("run_id", UUID.class),
                                        rs.getString("backup_id"),
                                        rs.getString("backup_manifest_sha256"),
                                        rs.getString("verification")),
                        limit);
        requireSameActor(actor, "ops:backup:view");
        return result;
    }

    private void read(Path directory, Path file) {
        try {
            if (!ordinaryDirectory(directory)) return;
            var before =
                    Files.readAttributes(
                            file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            String filename = file.getFileName().toString();
            if (filename.length() > 300 // hardcode-ok: source_file 数据库列长
                    || !before.isRegularFile()
                    || before.isOther()
                    || Files.isSymbolicLink(file)
                    || !file.toRealPath().getParent().equals(directory.toRealPath())
                    || before.size() > STATUS_BYTES) return;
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
            var after =
                    Files.readAttributes(
                            file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (!ordinaryDirectory(directory)
                    || !after.isRegularFile()
                    || after.isOther()
                    || !Objects.equals(before.fileKey(), after.fileKey())
                    || before.size() != after.size()
                    || after.size() != bytes.length
                    || !before.lastModifiedTime().equals(after.lastModifiedTime())
                    || !file.toRealPath().getParent().equals(directory.toRealPath())) return;
            JsonNode json = strictObject(bytes);
            if (json == null) return;
            for (String key : json.properties().stream().map(Map.Entry::getKey).toList())
                if (!STATUS_FIELDS.contains(key)) return;
            String kind = string(json, "kind"), status = string(json, "status");
            if (!Set.of("DB_FULL", "DB_INCR", "WAL_ARCHIVE", "FILES", "RESTORE_TEST").contains(kind)
                    || !Set.of("OK", "FAILED").contains(status)) return;
            OffsetDateTime started = OffsetDateTime.parse(string(json, "startedAt"));
            OffsetDateTime finished =
                    json.path("finishedAt").isNull() || json.path("finishedAt").isMissingNode()
                            ? null
                            : OffsetDateTime.parse(string(json, "finishedAt"));
            OffsetDateTime now = OffsetDateTime.now(clock);
            if (started.isAfter(now)
                    || finished != null && (finished.isBefore(started) || finished.isAfter(now))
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
            String summary = status.equals("OK") ? "备份状态报告成功" : "备份状态报告失败";
            if (json.has("fileScope") || json.has("restoreProof")) {
                if (!status.equals("OK")
                        || target == null
                        || sizeBytes == null
                        || json.has("fileScope") == json.has("restoreProof")) return;
                summary =
                        json.has("fileScope")
                                ? fileSummary(json.path("fileScope"), kind, target, sizeBytes)
                                : restoreSummary(json.path("restoreProof"), kind);
            }
            LocalDate planned = null;
            UUID run = null;
            String backup = null, hash = null, verification = null;
            if (json.has("runId")
                    || json.has("plannedDay")
                    || json.has("backupId")
                    || json.has("backupManifestSha256")
                    || json.has("verification")) {
                if (!kind.equals("DB_FULL") || target == null || !json.has("plannedDay")) return;
                String execution = string(json, "runId");
                run = UUID.fromString(execution);
                if (!run.toString().equals(execution) || run.equals(new UUID(0, 0))) return;
                if (json.hasNonNull("plannedDay")) {
                    String day = string(json, "plannedDay");
                    planned = LocalDate.parse(day);
                    if (!day.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}")
                            || planned.getYear() < 1
                            || planned.isAfter(started.atZoneSameInstant(PLANT_ZONE).toLocalDate()))
                        return;
                }
                if (status.equals("OK")) {
                    backup = string(json, "backupId");
                    hash = string(json, "backupManifestSha256");
                    verification = string(json, "verification");
                    if (sizeBytes == null
                            || sizeBytes <= 0
                            || !hash.matches("[0-9a-f]{64}")
                            || !verification.equals("PG_VERIFYBACKUP")
                            || !backup.matches("[0-9]{8}-[0-9]{4}-full")) return;
                    LocalDateTime.parse(backup, BACKUP_ID);
                } else if (json.has("backupId")
                        || json.has("backupManifestSha256")
                        || json.has("verification")) return;
            }
            jdbc.update(
                    "insert into sys.ops_backup_run(id,created_at,kind,started_at,finished_at,status,size_bytes,target,message,source_file,planned_day,run_id,backup_id,backup_manifest_sha256,verification) values(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?) on conflict(source_file) do nothing",
                    ids.newId(),
                    OffsetDateTime.now(clock),
                    kind,
                    started,
                    finished,
                    status,
                    sizeBytes,
                    target,
                    summary,
                    filename,
                    planned,
                    run,
                    backup,
                    hash,
                    verification);
        } catch (org.springframework.dao.DataAccessException ex) {
            throw ex;
        } catch (IOException | RuntimeException ex) {
            /* 只忽略非法状态输入，不保存解析异常或原始内容。 */
        }
    }

    // WP-1.18：受保护的任务报告保留逐分类明细，控制台只回传合计。禁止转发文件路径或任务正文。
    private String fileSummary(JsonNode scope, String kind, String target, long expectedBytes) {
        if (!kind.equals("FILES") || !target.matches("online-files-[0-9]{4}") || !scope.isArray())
            throw new IllegalArgumentException("文件备份范围无效");
        var categories = new HashSet<String>();
        long count = 0;
        long bytes = 0;
        for (var item : scope) {
            if (!item.isObject()
                    || item.size() != 4 // hardcode-ok: 分类范围四个固定字段
                    || !categories.add(digest(item, "categorySha256")))
                throw new IllegalArgumentException("文件分类无效或重复");
            digest(item, "treeSha256");
            long files = nonNegative(item.path("fileCount"));
            long size = nonNegative(item.path("sizeBytes"));
            if (files == 0 && size > 0) throw new IllegalArgumentException("空分类大小无效");
            count = Math.addExact(count, files);
            bytes = Math.addExact(bytes, size);
        }
        if (bytes != expectedBytes) throw new IllegalArgumentException("文件合计与范围不符");
        return "在线文件 "
                + target.substring("online-files-".length())
                + " 年 · "
                + categories.size()
                + " 个分类 · "
                + count
                + " 个文件";
    }

    private String restoreSummary(JsonNode proof, String kind) {
        if (!kind.equals("RESTORE_TEST")
                || !proof.isObject()
                || proof.size() != 4) // hardcode-ok: 结构恢复四个固定字段
        throw new IllegalArgumentException("恢复依据无效");
        digest(proof, "releasePackageSha256");
        digest(proof, "backupManifestSha256");
        String id = string(proof, "backupId");
        long length = nonNegative(proof.path("chainLength"));
        if (!id.matches("[0-9]{8}-[0-9]{4}-(full|incr)")
                || length < 1
                || length > 128 // hardcode-ok: Get-EamRestoreChain 链长技术上限
                || (length == 1) != id.endsWith("-full"))
            throw new IllegalArgumentException("恢复点与依赖不一致");
        LocalDateTime.parse(id.replace("-incr", "-full"), BACKUP_ID);
        return "结构核验 " + id + " · " + length + " 份备份";
    }

    private long nonNegative(JsonNode n) {
        if (!n.isIntegralNumber() || !n.canConvertToLong() || n.asLong() < 0)
            throw new IllegalArgumentException("备份计数无效");
        return n.asLong();
    }

    private String digest(JsonNode node, String key) {
        String value = string(node, key);
        if (!value.matches("[0-9a-f]{64}")) throw new IllegalArgumentException("备份摘要无效");
        return value;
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
        // Q-639：同一快照内查实际最后一次与本计划日。重复文件不增加成绩，冲突执行或制品不能择优。
        LocalDate day = now.atZoneSameInstant(PLANT_ZONE).toLocalDate();
        var valid =
                jdbc.query(
                        """
            with verified as (
             select b.* from sys.ops_backup_run b
             where b.kind='DB_FULL' and b.status='OK' and b.size_bytes>0 and b.finished_at between b.started_at and ?
               and b.verification='PG_VERIFYBACKUP' and b.run_id is not null and b.target is not null
               and b.backup_id is not null and b.backup_manifest_sha256 is not null
               and not exists(select 1 from sys.ops_backup_run c
                  where (c.run_id=b.run_id or (c.target=b.target and c.backup_id=b.backup_id))
                  and (c.run_id,c.planned_day,c.target,c.backup_id,c.backup_manifest_sha256,c.started_at,c.finished_at,c.status,c.size_bytes)
                    is distinct from (b.run_id,b.planned_day,b.target,b.backup_id,b.backup_manifest_sha256,b.started_at,b.finished_at,b.status,b.size_bytes))
            )
            (select * from verified order by finished_at desc,id desc limit 1)
            union all (select * from verified where planned_day=? order by finished_at desc,id desc limit 1)
            """,
                        (rs, n) ->
                                new BackupState.DailyFull(
                                        rs.getObject("planned_day", LocalDate.class),
                                        rs.getObject("run_id", UUID.class),
                                        rs.getString("backup_id"),
                                        rs.getString("backup_manifest_sha256"),
                                        rs.getObject("finished_at", OffsetDateTime.class)),
                        now,
                        day);
        OffsetDateTime last =
                valid.stream()
                        .map(BackupState.DailyFull::finishedAt)
                        .max(Comparator.naturalOrder())
                        .orElse(null);
        var daily = valid.stream().filter(r -> day.equals(r.plannedDay())).findFirst().orElse(null);
        boolean overdue =
                last == null
                        || Duration.between(last, now).compareTo(Duration.ofMinutes(threshold)) > 0;
        return new BackupState(
                overdue,
                last,
                threshold,
                last == null
                        ? "NO_DATABASE_SUCCESS"
                        : overdue ? "DATABASE_BACKUP_OVERDUE" : "CURRENT",
                day,
                daily);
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
        JsonNode notice;
        try {
            String configured = parameters.requiredValue("ops.backup.notice");
            if (configured == null || configured.length() > STATUS_BYTES)
                throw new IllegalArgumentException();
            notice = strictObject(configured.getBytes(StandardCharsets.UTF_8));
            // hardcode-ok: Q-416：公告协议恰好title/body两字段，文本来自ParamApi。
            if (notice == null
                    || notice.size() != PROTOCOL_NOTICE_FIELD_COUNT
                    || !notice.path("title").isString()
                    || !notice.path("body").isString()) throw new IllegalArgumentException();
        } catch (IOException | RuntimeException exception) {
            throw new BizException(OpsErrors.INVALID_CONFIGURATION);
        }
        String title = string(notice, "title"), body = string(notice, "body");
        // hardcode-ok: Q-416：公告title200/body4000为输入长度预算，内容来自ParamApi。
        if (title.isBlank() || title.length() > 200 || body.isBlank() || body.length() > 4000)
            throw new BizException(OpsErrors.INVALID_CONFIGURATION);
        int recorded = 0;
        for (var recipient : recipients) {
            if (!permissions.has(recipient.id(), "ops:backup:view")) continue;
            notify.publish(
                    new NotifyCommand(
                            recipient.id(),
                            "ops.backup.overdue",
                            "WARNING",
                            title,
                            body,
                            null,
                            null));
            recorded++;
        }
        if (recorded > 0)
            jdbc.update(
                    "update sys.ops_backup_alert set notified=true,updated_at=?,version=version+1 where id=?",
                    now,
                    alert.id());
    }

    /** Q-339：本机Java路径属性与实际路径复核，不宣称替代Windows真实ACL/句柄竞态验收。 */
    private boolean ordinaryDirectory(Path directory) throws IOException {
        for (Path current = directory; current != null; current = current.getParent()) {
            var attributes =
                    Files.readAttributes(
                            current, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (!attributes.isDirectory()
                    || attributes.isSymbolicLink()
                    || attributes.isOther()
                    || !current.toRealPath().equals(current.toRealPath(LinkOption.NOFOLLOW_LINKS)))
                return false;
        }
        return true;
    }

    private JsonNode strictObject(byte[] bytes) throws IOException {
        if (bytes.length == 0 || bytes.length > STATUS_BYTES) return null;
        String text =
                StandardCharsets.UTF_8
                        .newDecoder()
                        .onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT)
                        .decode(ByteBuffer.wrap(bytes))
                        .toString();
        if (text.startsWith("\uFEFF")) text = text.substring(1);
        try (var parser = STRICT_JSON.createParser(text)) {
            if (parser.nextToken() != JsonToken.START_OBJECT) return null;
            parser.skipChildren();
            if (parser.nextToken() != null) return null;
        }
        var json = mapper.readTree(text);
        return json != null && json.isObject() ? json : null;
    }

    private void requireSameActor(UUID actor, String permission) {
        if (!actor.equals(require(permission))) throw new BizException(OpsErrors.PERMISSION_DENIED);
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
