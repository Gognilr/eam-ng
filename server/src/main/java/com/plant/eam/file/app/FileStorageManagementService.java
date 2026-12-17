package com.plant.eam.file.app;

import com.plant.eam.audit.api.AuditApi;
import com.plant.eam.audit.api.AuditCommand;
import com.plant.eam.common.Ids;
import com.plant.eam.common.api.BizException;
import com.plant.eam.file.api.FileCategoryRuleCommand;
import com.plant.eam.file.api.FileCategoryRuleView;
import com.plant.eam.file.api.FileStorageStatsView;
import com.plant.eam.file.api.FileStorageStatsView.MonthGrowth;
import com.plant.eam.file.api.FileStorageStatsView.VolumeStats;
import com.plant.eam.file.api.FileVolumeCommand;
import com.plant.eam.file.api.FileVolumeView;
import com.plant.eam.file.domain.FileErrors;
import com.plant.eam.iam.api.CurrentUserApi;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Clock;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Service
public class FileStorageManagementService implements com.plant.eam.file.api.FileOperationsApi {

    private static final ZoneId BUSINESS_ZONE = ZoneId.of("Asia/Shanghai");

    private final JdbcTemplate jdbcTemplate;
    private final CurrentUserApi currentUserApi;
    private final AuditApi auditApi;
    private final ObjectMapper objectMapper;
    private final Ids ids;
    private final Clock clock;

    public FileStorageManagementService(
            JdbcTemplate jdbcTemplate,
            CurrentUserApi currentUserApi,
            AuditApi auditApi,
            ObjectMapper objectMapper,
            Ids ids,
            Clock clock) {
        this.jdbcTemplate = jdbcTemplate;
        this.currentUserApi = currentUserApi;
        this.auditApi = auditApi;
        this.objectMapper = objectMapper;
        this.ids = ids;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public List<FileVolumeView> volumes() {
        return jdbcTemplate.query(
                "select code, name, root_path, kind, status, capacity_bytes, observed_capacity_bytes, warn_percent, used_bytes, free_bytes, last_check_at, description from sys.file_volume order by code",
                (rs, rowNum) ->
                        new FileVolumeView(
                                rs.getString("code"),
                                rs.getString("name"),
                                rs.getString("root_path"),
                                rs.getString("kind"),
                                rs.getString("status"),
                                rs.getObject("capacity_bytes", Long.class),
                                rs.getObject("observed_capacity_bytes", Long.class),
                                rs.getInt("warn_percent"),
                                rs.getObject("used_bytes", Long.class),
                                rs.getObject("free_bytes", Long.class),
                                rs.getObject("last_check_at", OffsetDateTime.class),
                                rs.getString("description")));
    }

    @Transactional
    public FileVolumeView createVolume(FileVolumeCommand command) {
        validateVolume(command);
        Path root = configuredRoot(command.rootPath());
        ensureAvailableRoot(root, command.status());
        OffsetDateTime now = OffsetDateTime.now(clock);
        UUID id = ids.newId();
        UUID actorId = currentUserApi.current().id();
        try {
            if (command.warnPercent() == null) {
                jdbcTemplate.update(
                        "insert into sys.file_volume (id, created_at, created_by, updated_at, updated_by, version, code, name, root_path, kind, status, capacity_bytes, description) values (?, ?, ?, ?, ?, 0, ?, ?, ?, ?, ?, ?, ?)",
                        id,
                        now,
                        actorId,
                        now,
                        actorId,
                        command.code(),
                        command.name(),
                        root.toString(),
                        command.kind(),
                        command.status(),
                        command.capacityBytes(),
                        command.description());
            } else {
                jdbcTemplate.update(
                        "insert into sys.file_volume (id, created_at, created_by, updated_at, updated_by, version, code, name, root_path, kind, status, capacity_bytes, warn_percent, description) values (?, ?, ?, ?, ?, 0, ?, ?, ?, ?, ?, ?, ?, ?)",
                        id,
                        now,
                        actorId,
                        now,
                        actorId,
                        command.code(),
                        command.name(),
                        root.toString(),
                        command.kind(),
                        command.status(),
                        command.capacityBytes(),
                        command.warnPercent(),
                        command.description());
            }
        } catch (DuplicateKeyException exception) {
            throw new BizException(FileErrors.STORAGE_VOLUME_CONFLICT);
        }
        audit("STORAGE_VOLUME_CREATED", "创建文件存储卷", Map.of("code", command.code()));
        return volume(command.code());
    }

    @Transactional
    public FileVolumeView updateVolume(String code, FileVolumeCommand command) {
        FileVolumeView existing = volume(code);
        String name = value(command.name(), existing.name());
        String rootPath = value(command.rootPath(), existing.rootPath());
        String kind = value(command.kind(), existing.kind());
        String status = value(command.status(), existing.status());
        Long capacityBytes =
                command.capacityBytes() == null
                        ? existing.capacityBytes()
                        : command.capacityBytes();
        Integer warnPercent =
                command.warnPercent() == null ? existing.warnPercent() : command.warnPercent();
        String description =
                command.description() == null ? existing.description() : command.description();
        validateVolume(
                new FileVolumeCommand(
                        code,
                        name,
                        rootPath,
                        kind,
                        status,
                        capacityBytes,
                        warnPercent,
                        description));
        boolean referenced = volumeHasFiles(code);
        if (referenced
                && (!existing.rootPath().equals(rootPath) || !existing.kind().equals(kind))) {
            throw new BizException(FileErrors.STORAGE_VOLUME_INVALID);
        }
        Path root = configuredRoot(rootPath);
        ensureAvailableRoot(root, status);
        OffsetDateTime now = OffsetDateTime.now(clock);
        jdbcTemplate.update(
                "update sys.file_volume set name = ?, root_path = ?, kind = ?, status = ?, capacity_bytes = ?, warn_percent = ?, description = ?, updated_at = ?, updated_by = ?, version = version + 1 where code = ?",
                name,
                root.toString(),
                kind,
                status,
                capacityBytes,
                warnPercent,
                description,
                now,
                currentUserApi.current().id(),
                code);
        audit("STORAGE_VOLUME_UPDATED", "维护文件存储卷", Map.of("code", code, "status", status));
        return volume(code);
    }

    @Transactional(readOnly = true)
    public List<FileCategoryRuleView> categoryRules() {
        return jdbcTemplate.query(
                "select category, volume_code, path_pattern, max_size_mb, allowed_types, thumbnail, encrypt, image_max_edge, retention::text as retention from sys.file_category_rule order by category",
                (rs, rowNum) ->
                        new FileCategoryRuleView(
                                rs.getString("category"),
                                rs.getString("volume_code"),
                                rs.getString("path_pattern"),
                                rs.getInt("max_size_mb"),
                                stringArray(rs.getArray("allowed_types")),
                                rs.getBoolean("thumbnail"),
                                rs.getBoolean("encrypt"),
                                rs.getObject("image_max_edge", Integer.class),
                                readJson(rs.getString("retention"))));
    }

    @Transactional
    public FileCategoryRuleView updateCategoryRule(
            String category, FileCategoryRuleCommand command) {
        if (command == null
                || blank(command.volumeCode())
                || blank(command.pathPattern())
                || command.maxSizeMb() == null
                || command.maxSizeMb() <= 0
                || command.allowedTypes() == null
                || command.allowedTypes().isEmpty()
                || command.thumbnail() == null
                || command.encrypt() == null
                || !validPathPattern(command.pathPattern())) {
            throw new BizException(FileErrors.STORAGE_VOLUME_INVALID);
        }
        if (!volumeExists(command.volumeCode(), true)) {
            throw new BizException(FileErrors.STORAGE_VOLUME_INVALID);
        }
        OffsetDateTime now = OffsetDateTime.now(clock);
        int updated =
                jdbcTemplate.update(
                        connection -> {
                            PreparedStatement statement =
                                    connection.prepareStatement(
                                            "update sys.file_category_rule set volume_code = ?, path_pattern = ?, max_size_mb = ?, allowed_types = ?, thumbnail = ?, encrypt = ?, image_max_edge = ?, retention = ?::jsonb, updated_at = ?, updated_by = ?, version = version + 1 where category = ?");
                            statement.setString(1, command.volumeCode());
                            statement.setString(2, command.pathPattern());
                            statement.setInt(3, command.maxSizeMb());
                            statement.setArray(
                                    4,
                                    connection.createArrayOf(
                                            "varchar",
                                            command.allowedTypes().toArray(String[]::new)));
                            statement.setBoolean(5, command.thumbnail());
                            statement.setBoolean(6, command.encrypt());
                            statement.setObject(7, command.imageMaxEdge());
                            statement.setString(8, json(command.retention()));
                            statement.setObject(9, now);
                            statement.setObject(10, currentUserApi.current().id());
                            statement.setString(11, category);
                            return statement;
                        });
        if (updated != 1) {
            throw new BizException(FileErrors.CATEGORY_NOT_CONFIGURED);
        }
        audit(
                "CATEGORY_RULE_UPDATED",
                "维护文件分类规则",
                Map.of("category", category, "volumeCode", command.volumeCode()));
        return categoryRule(category);
    }

    @Transactional
    public FileStorageStatsView stats() {
        List<StorageRow> rows =
                jdbcTemplate.query(
                        "select code, root_path, kind, status, capacity_bytes, observed_capacity_bytes, used_bytes, free_bytes, last_check_at from sys.file_volume order by code",
                        (rs, rowNum) ->
                                new StorageRow(
                                        rs.getString("code"),
                                        rs.getString("root_path"),
                                        rs.getString("kind"),
                                        rs.getString("status"),
                                        rs.getObject("capacity_bytes", Long.class),
                                        rs.getObject("observed_capacity_bytes", Long.class),
                                        rs.getObject("used_bytes", Long.class),
                                        rs.getObject("free_bytes", Long.class),
                                        rs.getObject("last_check_at", OffsetDateTime.class)));
        List<VolumeStats> stats = new ArrayList<>(rows.size());
        for (StorageRow row : rows) {
            stats.add(volumeStats(row));
        }
        return new FileStorageStatsView(List.copyOf(stats));
    }

    private VolumeStats volumeStats(StorageRow row) {
        Long capacity =
                row.configuredCapacityBytes() == null
                        ? row.observedCapacityBytes()
                        : row.configuredCapacityBytes();
        Long used = row.usedBytes();
        Long free = row.freeBytes();
        OffsetDateTime checkedAt = row.lastCheckAt();
        if (!"OFFLINE".equals(row.status())) {
            try {
                Path root = Path.of(row.rootPath()).toAbsolutePath().normalize();
                long currentUsed;
                try (var paths = Files.walk(root)) {
                    currentUsed =
                            paths.filter(Files::isRegularFile)
                                    .mapToLong(FileStorageManagementService::fileSize)
                                    .sum();
                }
                var store = Files.getFileStore(root);
                long actualCapacity = store.getTotalSpace();
                long actualFree = store.getUsableSpace();
                capacity =
                        row.configuredCapacityBytes() == null
                                ? actualCapacity
                                : row.configuredCapacityBytes();
                used = currentUsed;
                free =
                        row.configuredCapacityBytes() == null
                                ? actualFree
                                : Math.max(0, capacity - currentUsed);
                checkedAt = OffsetDateTime.now(clock);
                jdbcTemplate.update(
                        "update sys.file_volume set observed_capacity_bytes = ?, used_bytes = ?, free_bytes = ?, last_check_at = ?, updated_at = ?, version = version + 1 where code = ?",
                        actualCapacity,
                        used,
                        free,
                        checkedAt,
                        checkedAt,
                        row.code());
            } catch (IOException exception) {
                // 物理卷暂时不可访问时返回最近一次有效快照。
            }
        }
        List<MonthGrowth> growth = monthlyGrowth(row.code());
        OffsetDateTime estimatedFullAt = estimateFullAt(used, capacity, growth);
        return new VolumeStats(
                row.code(),
                row.kind(),
                row.status(),
                used,
                free,
                capacity,
                checkedAt,
                estimatedFullAt,
                growth);
    }

    private List<MonthGrowth> monthlyGrowth(String volumeCode) {
        LocalDate today = LocalDate.ofInstant(clock.instant(), BUSINESS_ZONE);
        YearMonth currentMonth = YearMonth.from(today);
        YearMonth startMonth = currentMonth.minusMonths(12);
        Map<YearMonth, Long> values = new HashMap<>();
        jdbcTemplate.query(
                "select date_trunc('month', created_at at time zone ?)::date as month, sum(size_bytes) as added_bytes from sys.file_blob where volume_code = ? and status <> 'PURGED' and created_at >= ? and created_at < ? group by 1 order by 1",
                rs -> {
                    LocalDate monthDate = rs.getObject("month", LocalDate.class);
                    values.put(YearMonth.from(monthDate), rs.getLong("added_bytes"));
                },
                BUSINESS_ZONE.getId(),
                volumeCode,
                startMonth.atDay(1).atStartOfDay(BUSINESS_ZONE).toOffsetDateTime(),
                currentMonth.atDay(1).atStartOfDay(BUSINESS_ZONE).toOffsetDateTime());
        List<MonthGrowth> result = new ArrayList<>(12);
        for (int index = 0; index < 12; index++) { // hardcode-ok: P3 第 3.4 节规定返回最近 12 个完整月份。
            YearMonth month = startMonth.plusMonths(index);
            result.add(new MonthGrowth(month, values.getOrDefault(month, 0L)));
        }
        return List.copyOf(result);
    }

    private OffsetDateTime estimateFullAt(
            Long used, Long capacity, List<MonthGrowth> monthlyGrowth) {
        if (used == null || capacity == null || capacity <= 0 || used >= capacity) {
            return null;
        }
        double averagePositiveGrowth =
                monthlyGrowth.stream()
                        .mapToLong(MonthGrowth::addedBytes)
                        .filter(bytes -> bytes > 0)
                        .average()
                        .orElse(0);
        if (averagePositiveGrowth <= 0) {
            return null;
        }
        long months = (long) Math.ceil((capacity - used) / averagePositiveGrowth);
        return OffsetDateTime.now(clock).plusMonths(months);
    }

    private FileVolumeView volume(String code) {
        return jdbcTemplate
                .query(
                        "select code, name, root_path, kind, status, capacity_bytes, observed_capacity_bytes, warn_percent, used_bytes, free_bytes, last_check_at, description from sys.file_volume where code = ?",
                        (rs, rowNum) ->
                                new FileVolumeView(
                                        rs.getString("code"),
                                        rs.getString("name"),
                                        rs.getString("root_path"),
                                        rs.getString("kind"),
                                        rs.getString("status"),
                                        rs.getObject("capacity_bytes", Long.class),
                                        rs.getObject("observed_capacity_bytes", Long.class),
                                        rs.getInt("warn_percent"),
                                        rs.getObject("used_bytes", Long.class),
                                        rs.getObject("free_bytes", Long.class),
                                        rs.getObject("last_check_at", OffsetDateTime.class),
                                        rs.getString("description")),
                        code)
                .stream()
                .findFirst()
                .orElseThrow(() -> new BizException(FileErrors.STORAGE_PATH_INVALID));
    }

    private FileCategoryRuleView categoryRule(String category) {
        return categoryRules().stream()
                .filter(rule -> rule.category().equals(category))
                .findFirst()
                .orElseThrow(() -> new BizException(FileErrors.CATEGORY_NOT_CONFIGURED));
    }

    private JsonNode readJson(String json) {
        if (json == null) {
            return null;
        }
        try {
            return objectMapper.readTree(json);
        } catch (Exception exception) {
            throw new BizException(FileErrors.STORAGE_VOLUME_INVALID);
        }
    }

    private String json(JsonNode value) {
        if (value == null || value.isNull()) {
            return null;
        }
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception exception) {
            throw new BizException(FileErrors.STORAGE_VOLUME_INVALID);
        }
    }

    private boolean volumeExists(String code, boolean online) {
        String status =
                jdbcTemplate
                        .query(
                                "select status from sys.file_volume where code = ?",
                                (rs, rowNum) -> rs.getString(1),
                                code)
                        .stream()
                        .findFirst()
                        .orElse(null);
        return online ? "ONLINE".equals(status) : status != null;
    }

    private boolean volumeHasFiles(String code) {
        Boolean found =
                jdbcTemplate.queryForObject(
                        "select exists (select 1 from sys.file_blob where volume_code = ? or thumb_volume_code = ?) or exists (select 1 from sys.file_upload where volume_code = ?)",
                        Boolean.class,
                        code,
                        code,
                        code);
        return Boolean.TRUE.equals(found);
    }

    private void validateVolume(FileVolumeCommand command) {
        if (command == null
                || blank(command.code())
                || command.code().length() > 32 // hardcode-ok: P3 第 3.5 节 file_volume.code 列长度。
                || blank(command.name())
                || command.name().length() > 100 // hardcode-ok: P3 第 3.5 节 file_volume.name 列长度。
                || blank(command.rootPath())
                || !("ONLINE".equals(command.kind()) || "ARCHIVE".equals(command.kind()))
                || !("ONLINE".equals(command.status())
                        || "OFFLINE".equals(command.status())
                        || "READONLY".equals(command.status()))
                || (command.capacityBytes() != null && command.capacityBytes() <= 0)
                || (command.warnPercent() != null
                        && (command.warnPercent() < 1
                                || command.warnPercent()
                                        > 100))) { // hardcode-ok: 告警比例以百分数表示，范围为 1 到 100。
            throw new BizException(FileErrors.STORAGE_VOLUME_INVALID);
        }
    }

    private static Path configuredRoot(String rootPath) {
        try {
            if (rootPath.indexOf('\0') >= 0) {
                throw new IllegalArgumentException();
            }
            Path root = Path.of(rootPath);
            if (!root.isAbsolute() && !rootPath.startsWith("\\\\") && !rootPath.startsWith("//")) {
                throw new IllegalArgumentException();
            }
            return root.normalize();
        } catch (RuntimeException exception) {
            throw new BizException(FileErrors.STORAGE_VOLUME_INVALID);
        }
    }

    private static void ensureAvailableRoot(Path root, String status) {
        if (!"ONLINE".equals(status)) {
            return;
        }
        try {
            Files.createDirectories(root);
            if (!Files.isDirectory(root) || !Files.isReadable(root) || !Files.isWritable(root)) {
                throw new BizException(FileErrors.STORAGE_VOLUME_INVALID);
            }
        } catch (IOException exception) {
            throw new BizException(FileErrors.STORAGE_VOLUME_INVALID);
        }
    }

    private static boolean validPathPattern(String value) {
        String probe =
                value.replace("{yyyy}", "2026")
                        .replace("{MM}", "01")
                        .replace("{blobId}", "00000000-0000-0000-0000-000000000000")
                        .replace("{ext}", "bin");
        try {
            Path path = Path.of(probe).normalize();
            return value.contains("{blobId}")
                    && !path.isAbsolute()
                    && !path.startsWith("..")
                    && !probe.contains("{")
                    && !probe.contains("}");
        } catch (RuntimeException exception) {
            return false;
        }
    }

    private void audit(String action, String summary, Map<String, Object> detail) {
        auditApi.log(
                new AuditCommand(
                        "CONFIG",
                        action,
                        "file",
                        null,
                        null,
                        currentUserApi.current().id(),
                        null,
                        summary,
                        detail));
    }

    private static String value(String candidate, String fallback) {
        return candidate == null ? fallback : candidate;
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }

    private static List<String> stringArray(java.sql.Array array) {
        if (array == null) {
            return List.of();
        }
        try {
            Object[] values = (Object[]) array.getArray();
            return java.util.Arrays.stream(values).map(Object::toString).toList();
        } catch (SQLException exception) {
            throw new IllegalStateException("读取文件分类配置失败", exception);
        }
    }

    private static long fileSize(Path path) {
        try {
            return Files.size(path);
        } catch (IOException exception) {
            return 0;
        }
    }

    private record StorageRow(
            String code,
            String rootPath,
            String kind,
            String status,
            Long configuredCapacityBytes,
            Long observedCapacityBytes,
            Long usedBytes,
            Long freeBytes,
            OffsetDateTime lastCheckAt) {}
}
