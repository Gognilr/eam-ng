package com.plant.eam.file.app;

import com.plant.eam.audit.api.AuditApi;
import com.plant.eam.audit.api.AuditCommand;
import com.plant.eam.common.Ids;
import com.plant.eam.common.api.BizException;
import com.plant.eam.file.api.FileArchiveJobCommand;
import com.plant.eam.file.api.FileArchiveJobView;
import com.plant.eam.file.domain.FileErrors;
import com.plant.eam.iam.api.CurrentUserApi;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

@Service
public class FileArchiveService {

    private static final ZoneId BUSINESS_ZONE = ZoneId.of("Asia/Shanghai");
    private final JdbcTemplate jdbcTemplate;
    private final FileService fileService;
    private final CurrentUserApi currentUserApi;
    private final AuditApi auditApi;
    private final ObjectMapper objectMapper;
    private final Ids ids;
    private final Clock clock;
    private final TransactionTemplate claimTransaction;

    public FileArchiveService(
            JdbcTemplate jdbcTemplate,
            FileService fileService,
            CurrentUserApi currentUserApi,
            AuditApi auditApi,
            ObjectMapper objectMapper,
            Ids ids,
            Clock clock,
            PlatformTransactionManager transactionManager) {
        this.jdbcTemplate = jdbcTemplate;
        this.fileService = fileService;
        this.currentUserApi = currentUserApi;
        this.auditApi = auditApi;
        this.objectMapper = objectMapper;
        this.ids = ids;
        this.clock = clock;
        this.claimTransaction = new TransactionTemplate(transactionManager);
        this.claimTransaction.setPropagationBehavior(
                TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    public FileArchiveJobView create(FileArchiveJobCommand command) {
        if (command == null
                || !validYear(command.year())
                || command.categories() == null
                || command.categories().isEmpty()
                || command.categories().stream().anyMatch(value -> value == null || value.isBlank())
                || command.targetVolumeCode() == null
                || command.targetVolumeCode().isBlank()) {
            throw new BizException(FileErrors.ARCHIVE_TARGET_INVALID);
        }
        Boolean validTarget =
                jdbcTemplate.queryForObject(
                        "select exists (select 1 from sys.file_volume where code = ? and kind = 'ARCHIVE' and status = 'ONLINE')",
                        Boolean.class,
                        command.targetVolumeCode());
        if (!Boolean.TRUE.equals(validTarget)) {
            throw new BizException(FileErrors.ARCHIVE_TARGET_INVALID);
        }
        List<String> categories = command.categories().stream().distinct().sorted().toList();
        OffsetDateTime now = OffsetDateTime.now(clock);
        UUID jobId = ids.newId();
        UUID creatorId = currentUserApi.current().id();
        jdbcTemplate.update(
                connection -> {
                    var statement =
                            connection.prepareStatement(
                                    "insert into sys.file_archive_job (id, created_at, created_by, updated_at, updated_by, version, year, categories, target_volume_code, delete_online, status, total_count, copied_count, verified_count, failed_count, skipped_count, log) values (?, ?, ?, ?, ?, 0, ?, ?, ?, ?, 'PLANNED', 0, 0, 0, 0, 0, '[]'::jsonb)");
                    statement.setObject(1, jobId);
                    statement.setObject(2, now);
                    statement.setObject(3, creatorId);
                    statement.setObject(4, now);
                    statement.setObject(5, creatorId);
                    statement.setInt(6, command.year());
                    statement.setArray(
                            7,
                            connection.createArrayOf("varchar", categories.toArray(String[]::new)));
                    statement.setString(8, command.targetVolumeCode());
                    statement.setBoolean(9, command.deleteOnline());
                    return statement;
                });
        auditApi.log(
                new AuditCommand(
                        "CONFIG",
                        "ARCHIVE_JOB_CREATED",
                        "file",
                        null,
                        jobId,
                        creatorId,
                        null,
                        "创建文件年度结转任务",
                        Map.of(
                                "year", command.year(),
                                "categories", categories,
                                "targetVolumeCode", command.targetVolumeCode(),
                                "deleteOnline", command.deleteOnline())));
        return job(jobId);
    }

    public FileArchiveJobView job(UUID id) {
        return jdbcTemplate
                .query(
                        "select id, year, categories, target_volume_code, delete_online, status, total_count, copied_count, verified_count, failed_count, skipped_count, log::text as log from sys.file_archive_job where id = ?",
                        (rs, rowNum) -> {
                            try {
                                return new FileArchiveJobView(
                                        rs.getObject("id", UUID.class),
                                        rs.getInt("year"),
                                        stringArray(rs.getArray("categories")),
                                        rs.getString("target_volume_code"),
                                        rs.getBoolean("delete_online"),
                                        rs.getString("status"),
                                        rs.getInt("total_count"),
                                        rs.getInt("copied_count"),
                                        rs.getInt("verified_count"),
                                        rs.getInt("failed_count"),
                                        rs.getInt("skipped_count"),
                                        objectMapper.readTree(rs.getString("log")));
                            } catch (Exception exception) {
                                throw new IllegalStateException("读取文件归档任务失败", exception);
                            }
                        },
                        id)
                .stream()
                .findFirst()
                .orElseThrow(() -> new BizException(FileErrors.ARCHIVE_JOB_NOT_FOUND));
    }

    public void processPending() {
        UUID jobId = claimTransaction.execute(status -> claimNext());
        if (jobId != null) {
            process(jobId);
        }
    }

    private UUID claimNext() {
        List<UUID> pending =
                jdbcTemplate.query(
                        "select id from sys.file_archive_job where status = 'PLANNED' order by created_at, id limit 1 for update skip locked",
                        (rs, rowNum) -> rs.getObject("id", UUID.class));
        if (pending.isEmpty()) {
            return null;
        }
        UUID id = pending.getFirst();
        jdbcTemplate.update(
                "update sys.file_archive_job set status = 'RUNNING', updated_at = ?, version = version + 1 where id = ? and status = 'PLANNED'",
                OffsetDateTime.now(clock),
                id);
        return id;
    }

    private void process(UUID jobId) {
        FileArchiveJobView job = job(jobId);
        UUID ownerId =
                jdbcTemplate.queryForObject(
                        "select created_by from sys.file_archive_job where id = ?",
                        UUID.class,
                        jobId);
        OffsetDateTime start = yearStart(job.year());
        OffsetDateTime end = start.plusYears(1);
        List<BlobCandidate> candidates = candidates(job, start, end);
        List<Map<String, Object>> log = new ArrayList<>();
        int copied = 0;
        int verified = 0;
        int failed = 0;
        int skipped = 0;
        updateProgress(jobId, candidates.size(), copied, verified, failed, skipped, log, "RUNNING");
        for (BlobCandidate blob : candidates) {
            try {
                int totalReferences = referenceCount(blob.id());
                int selectedReferences =
                        selectedReferenceCount(blob.id(), start, end, job.categories());
                if (totalReferences != selectedReferences) {
                    skipped++;
                    log.add(
                            Map.of(
                                    "blobId", blob.id().toString(),
                                    "result", "SKIPPED",
                                    "reason", "共享内容还被选择范围外的文件对象引用"));
                    updateProgress(
                            jobId,
                            candidates.size(),
                            copied,
                            verified,
                            failed,
                            skipped,
                            log,
                            "RUNNING");
                    continue;
                }
                if ("PURGED".equals(blob.status())) {
                    skipped++;
                    log.add(
                            Map.of(
                                    "blobId",
                                    blob.id().toString(),
                                    "result",
                                    "SKIPPED",
                                    "reason",
                                    "内容已清理"));
                    updateProgress(
                            jobId,
                            candidates.size(),
                            copied,
                            verified,
                            failed,
                            skipped,
                            log,
                            "RUNNING");
                    continue;
                }
                if (blob.volumeCode().equals(job.targetVolumeCode())) {
                    verified++;
                    log.add(Map.of("blobId", blob.id().toString(), "result", "ALREADY_ARCHIVED"));
                    updateProgress(
                            jobId,
                            candidates.size(),
                            copied,
                            verified,
                            failed,
                            skipped,
                            log,
                            "RUNNING");
                    continue;
                }
                copyAndVerify(blob, job, ownerId);
                copied++;
                verified++;
                log.add(Map.of("blobId", blob.id().toString(), "result", "VERIFIED"));
            } catch (Exception exception) {
                failed++;
                log.add(
                        Map.of(
                                "blobId", blob.id().toString(),
                                "result", "FAILED",
                                "reason", errorCode(exception)));
            }
            updateProgress(
                    jobId, candidates.size(), copied, verified, failed, skipped, log, "RUNNING");
        }
        String finalStatus = failed == 0 ? "DONE" : "FAILED";
        updateProgress(
                jobId, candidates.size(), copied, verified, failed, skipped, log, finalStatus);
    }

    private List<BlobCandidate> candidates(
            FileArchiveJobView job, OffsetDateTime start, OffsetDateTime end) {
        return jdbcTemplate.query(
                connection -> {
                    var statement =
                            connection.prepareStatement(
                                    "select distinct b.id, b.volume_code, b.rel_path, b.status from sys.file_blob b join sys.file_object o on o.blob_id = b.id where o.created_at >= ? and o.created_at < ? and o.category = any (?) order by b.id");
                    statement.setObject(1, start);
                    statement.setObject(2, end);
                    statement.setArray(
                            3,
                            connection.createArrayOf(
                                    "varchar", job.categories().toArray(String[]::new)));
                    return statement;
                },
                (rs, rowNum) ->
                        new BlobCandidate(
                                rs.getObject("id", UUID.class),
                                rs.getString("volume_code"),
                                rs.getString("rel_path"),
                                rs.getString("status")));
    }

    private int referenceCount(UUID blobId) {
        Integer count =
                jdbcTemplate.queryForObject(
                        "select count(*) from sys.file_object where blob_id = ?",
                        Integer.class,
                        blobId);
        return count == null ? 0 : count;
    }

    private int selectedReferenceCount(
            UUID blobId, OffsetDateTime start, OffsetDateTime end, List<String> categories) {
        Integer count =
                jdbcTemplate.query(
                        connection -> {
                            var statement =
                                    connection.prepareStatement(
                                            "select count(*) from sys.file_object where blob_id = ? and created_at >= ? and created_at < ? and category = any (?)");
                            statement.setObject(1, blobId);
                            statement.setObject(2, start);
                            statement.setObject(3, end);
                            statement.setArray(
                                    4,
                                    connection.createArrayOf(
                                            "varchar", categories.toArray(String[]::new)));
                            return statement;
                        },
                        rs -> rs.next() ? rs.getInt(1) : 0);
        return count == null ? 0 : count;
    }

    private void copyAndVerify(BlobCandidate blob, FileArchiveJobView job, UUID ownerId)
            throws IOException {
        Path source =
                FileService.safePath(
                        fileService.volumeRoot(blob.volumeCode()), blob.relativePath());
        Path targetRoot = fileService.writableVolumeRoot(job.targetVolumeCode());
        Path target = FileService.safePath(targetRoot, blob.relativePath());
        if (!Files.isRegularFile(source)) {
            throw new IOException("在线原件不存在");
        }
        Files.createDirectories(target.getParent());
        Path temporary = target.resolveSibling(target.getFileName() + ".archive-part");
        try {
            Files.copy(source, temporary, StandardCopyOption.REPLACE_EXISTING);
            if (!sha256(source).equals(sha256(temporary))) {
                throw new IOException("归档副本 SHA-256 校验失败");
            }
            Files.move(
                    temporary,
                    target,
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE);
        } catch (java.nio.file.AtomicMoveNotSupportedException exception) {
            Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary);
        }
        OffsetDateTime now = OffsetDateTime.now(clock);
        int updated =
                jdbcTemplate.update(
                        "update sys.file_blob set volume_code = ?, status = 'ARCHIVED', archived_at = ?, online_copy_removed = false, updated_at = ?, updated_by = ?, version = version + 1 where id = ? and status <> 'PURGED'",
                        job.targetVolumeCode(),
                        now,
                        now,
                        ownerId,
                        blob.id());
        if (updated != 1) {
            throw new IOException("文件元数据已变化，归档未完成");
        }
        if (job.deleteOnline()) {
            Files.delete(source);
            jdbcTemplate.update(
                    "update sys.file_blob set online_copy_removed = true, updated_at = ?, updated_by = ?, version = version + 1 where id = ? and volume_code = ?",
                    now,
                    ownerId,
                    blob.id(),
                    job.targetVolumeCode());
        }
    }

    private String sha256(Path path) throws IOException {
        try (var input = Files.newInputStream(path)) {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[64 * 1024];
            int read;
            while ((read = input.read(buffer)) >= 0) {
                digest.update(buffer, 0, read);
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("JDK 不支持 SHA-256", exception);
        }
    }

    private void updateProgress(
            UUID jobId,
            int total,
            int copied,
            int verified,
            int failed,
            int skipped,
            List<Map<String, Object>> log,
            String status) {
        try {
            jdbcTemplate.update(
                    "update sys.file_archive_job set status = ?, total_count = ?, copied_count = ?, verified_count = ?, failed_count = ?, skipped_count = ?, log = ?::jsonb, updated_at = ?, version = version + 1 where id = ?",
                    status,
                    total,
                    copied,
                    verified,
                    failed,
                    skipped,
                    objectMapper.writeValueAsString(log),
                    OffsetDateTime.now(clock),
                    jobId);
        } catch (Exception exception) {
            throw new IllegalStateException("更新归档任务进度失败", exception);
        }
    }

    private String errorCode(Exception exception) {
        return exception instanceof BizException bizException
                ? bizException.code()
                : FileErrors.ARCHIVE_FAILED.code();
    }

    private static OffsetDateTime yearStart(int year) {
        return LocalDate.of(year, 1, 1).atStartOfDay(BUSINESS_ZONE).toOffsetDateTime();
    }

    private static boolean validYear(int year) {
        try {
            java.time.Year.of(year);
            return true;
        } catch (java.time.DateTimeException exception) {
            return false;
        }
    }

    private static List<String> stringArray(java.sql.Array array) throws java.sql.SQLException {
        Object[] values = (Object[]) array.getArray();
        return java.util.Arrays.stream(values).map(Object::toString).toList();
    }

    private record BlobCandidate(UUID id, String volumeCode, String relativePath, String status) {}
}
