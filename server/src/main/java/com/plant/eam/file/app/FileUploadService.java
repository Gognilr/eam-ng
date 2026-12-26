package com.plant.eam.file.app;

import com.plant.eam.common.Ids;
import com.plant.eam.common.api.BizException;
import com.plant.eam.file.api.FileInfo;
import com.plant.eam.file.api.FileUploadInitRequest;
import com.plant.eam.file.api.FileUploadSessionView;
import com.plant.eam.file.domain.FileErrors;
import com.plant.eam.iam.api.CurrentUser;
import com.plant.eam.iam.api.CurrentUserApi;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class FileUploadService {

    private static final int CHUNK_SIZE = 1024 * 1024;

    private final JdbcTemplate jdbcTemplate;
    private final FileService fileService;
    private final FileUploadStatusService statusService;
    private final TransactionTemplate completion;
    private final CurrentUserApi currentUserApi;
    private final Ids ids;
    private final Clock clock;

    public FileUploadService(
            JdbcTemplate jdbcTemplate,
            FileService fileService,
            FileUploadStatusService statusService,
            PlatformTransactionManager transactionManager,
            CurrentUserApi currentUserApi,
            Ids ids,
            Clock clock) {
        this.jdbcTemplate = jdbcTemplate;
        this.fileService = fileService;
        this.statusService = statusService;
        this.completion = new TransactionTemplate(transactionManager);
        this.currentUserApi = currentUserApi;
        this.ids = ids;
        this.clock = clock;
    }

    @Transactional
    public FileUploadSessionView initialize(FileUploadInitRequest request) {
        validateRequest(request);
        CurrentUser current = currentUserApi.current();
        if (request.deviceId() != null && !request.deviceId().equals(current.deviceId())) {
            throw new BizException(FileErrors.UPLOAD_SESSION_NOT_FOUND);
        }
        List<UploadSession> existing =
                jdbcTemplate.query(
                        "select file_id, created_by, category, original_name, total_size, chunk_size, expected_sha256, volume_code, received, temp_path, status, expires_at, device_id from sys.file_upload where file_id = ? for update",
                        (rs, rowNum) -> uploadSession(rs),
                        request.fileId());
        if (!existing.isEmpty()) {
            UploadSession session = existing.getFirst();
            if (!current.id().equals(session.ownerId())
                    || (session.deviceId() != null
                            && !session.deviceId().equals(current.deviceId()))) {
                throw new BizException(FileErrors.UPLOAD_SESSION_NOT_FOUND);
            }
            if (!sameRequest(session, request) || !"UPLOADING".equals(session.status())) {
                throw new BizException(FileErrors.CHUNK_CONFLICT);
            }
            if (!session.expiresAt().isAfter(OffsetDateTime.now(clock))) {
                throw new BizException(FileErrors.UPLOAD_SESSION_NOT_FOUND);
            }
            return view(session);
        }

        CategoryVolume category = categoryVolume(request.category());
        long maxBytes = Math.multiplyExact(category.maxSizeMb(), 1024L * 1024L);
        if (request.totalSize() > maxBytes) {
            throw new BizException(FileErrors.FILE_TOO_LARGE);
        }
        String relativeDirectory = ".uploads/" + request.fileId();
        Path directory =
                FileService.safePath(
                        fileService.writableVolumeRoot(category.volumeCode()), relativeDirectory);
        try {
            Files.createDirectories(directory);
        } catch (IOException exception) {
            throw new BizException(FileErrors.FILE_SAVE_FAILED);
        }

        OffsetDateTime now = OffsetDateTime.now(clock);
        OffsetDateTime expiresAt = now.plusDays(7);
        UUID rowId = ids.newId();
        jdbcTemplate.update(
                "insert into sys.file_upload (id, created_at, created_by, updated_at, updated_by, version, file_id, category, original_name, total_size, chunk_size, expected_sha256, volume_code, received, temp_path, status, expires_at, device_id) values (?, ?, ?, ?, ?, 0, ?, ?, ?, ?, ?, ?, ?, '{}', ?, 'UPLOADING', ?, ?)",
                rowId,
                now,
                current.id(),
                now,
                current.id(),
                request.fileId(),
                request.category(),
                safeName(request.originalName()),
                request.totalSize(),
                CHUNK_SIZE,
                request.expectedSha256().toLowerCase(),
                category.volumeCode(),
                relativeDirectory,
                expiresAt,
                current.deviceId());
        return new FileUploadSessionView(request.fileId(), CHUNK_SIZE, List.of(), expiresAt);
    }

    @Transactional
    public void putChunk(UUID fileId, int number, byte[] content) {
        CurrentUser current = currentUserApi.current();
        UploadSession session = requiredSession(fileId, current);
        int count = chunkCount(session.totalSize(), session.chunkSize());
        if (number < 0 || number >= count || content.length == 0) {
            throw new BizException(FileErrors.CHUNK_INVALID);
        }
        int expectedLength =
                (int)
                        Math.min(
                                session.chunkSize(),
                                session.totalSize() - ((long) number * session.chunkSize()));
        if (content.length != expectedLength) {
            throw new BizException(FileErrors.CHUNK_INVALID);
        }

        Path directory = sessionDirectory(session, true);
        Path chunk = directory.resolve(chunkName(number));
        if (session.received().contains(number)) {
            if (sameBytes(chunk, content)) {
                return;
            }
            throw new BizException(FileErrors.CHUNK_CONFLICT);
        }
        try {
            if (Files.exists(chunk)) {
                if (!sameBytes(chunk, content)) {
                    throw new BizException(FileErrors.CHUNK_CONFLICT);
                }
            } else {
                Files.write(
                        chunk, content, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
            }
        } catch (IOException exception) {
            throw new BizException(FileErrors.FILE_SAVE_FAILED);
        }
        jdbcTemplate.update(
                "update sys.file_upload set received = array_append(received, ?), updated_at = ?, updated_by = ?, version = version + 1 where file_id = ? and status = 'UPLOADING'",
                number,
                OffsetDateTime.now(clock),
                current.id(),
                fileId);
    }

    public FileInfo complete(UUID fileId) {
        // Q-634：校验失败须先提交 FAILED，再将原错误返回调用方。
        FileInfo result = completion.execute(tx -> completeLocked(fileId));
        if (result == null) throw new BizException(FileErrors.UPLOAD_CHECKSUM_MISMATCH);
        return result;
    }

    private FileInfo completeLocked(UUID fileId) {
        CurrentUser current = currentUserApi.current();
        UploadSession session = requiredSession(fileId, current);
        if ("COMPLETE".equals(session.status())) {
            return completedFileInfo(fileId, current.id());
        }
        if (!"UPLOADING".equals(session.status())) {
            throw new BizException(FileErrors.UPLOAD_SESSION_NOT_FOUND);
        }
        int count = chunkCount(session.totalSize(), session.chunkSize());
        if (session.received().size() != count) {
            throw new BizException(FileErrors.UPLOAD_INCOMPLETE);
        }

        Path directory = sessionDirectory(session, false);
        ByteArrayOutputStream assembled = new ByteArrayOutputStream((int) session.totalSize());
        MessageDigest digest = sha256Digest();
        try {
            for (int number = 0; number < count; number++) {
                if (!session.received().contains(number)) {
                    throw new BizException(FileErrors.UPLOAD_INCOMPLETE);
                }
                byte[] chunk = Files.readAllBytes(directory.resolve(chunkName(number)));
                assembled.write(chunk);
                digest.update(chunk);
            }
        } catch (IOException exception) {
            throw new BizException(FileErrors.FILE_READ_FAILED);
        }
        if (assembled.size() != session.totalSize()
                || !HexFormat.of()
                        .formatHex(digest.digest())
                        .equalsIgnoreCase(session.expectedSha256())) {
            statusService.markFailed(fileId, current.id());
            return null;
        }

        FileInfo info =
                fileService.uploadBytes(
                        assembled.toByteArray(),
                        session.originalName(),
                        session.category(),
                        fileId,
                        session.deviceId(),
                        session.volumeCode());
        int changed =
                jdbcTemplate.update(
                        "update sys.file_upload set status = 'COMPLETE', updated_at = ?, updated_by = ?, version = version + 1 where file_id = ? and status = 'UPLOADING'",
                        OffsetDateTime.now(clock),
                        current.id(),
                        fileId);
        if (changed != 1) throw new BizException(FileErrors.UPLOAD_SESSION_NOT_FOUND);
        TransactionSynchronizationManager.registerSynchronization(
                new TransactionSynchronization() {
                    @Override
                    public void afterCommit() {
                        deleteDirectory(directory);
                    }
                });
        return info;
    }

    private void validateRequest(FileUploadInitRequest request) {
        if (request == null
                || request.fileId() == null
                || request.category() == null
                || request.category().isBlank()
                || request.originalName() == null
                || request.originalName().isBlank()
                || request.totalSize() <= 0
                || request.expectedSha256() == null
                || !request.expectedSha256().matches("(?i)[0-9a-f]{64}")) {
            throw new BizException(FileErrors.CHUNK_INVALID);
        }
    }

    private CategoryVolume categoryVolume(String category) {
        return jdbcTemplate
                .query(
                        "select c.volume_code, c.max_size_mb from sys.file_category_rule c join sys.file_volume v on v.code = c.volume_code and v.status = 'ONLINE' where c.category = ?",
                        (rs, rowNum) ->
                                new CategoryVolume(
                                        rs.getString("volume_code"), rs.getInt("max_size_mb")),
                        category)
                .stream()
                .findFirst()
                .orElseThrow(() -> new BizException(FileErrors.CATEGORY_NOT_CONFIGURED));
    }

    private UploadSession requiredSession(UUID fileId, CurrentUser current) {
        // Q-633：写分片和完成均校验服务端身份，空终端仅适用于 Web。
        return jdbcTemplate
                .query(
                        "select file_id, created_by, category, original_name, total_size, chunk_size, expected_sha256, volume_code, received, temp_path, status, expires_at, device_id from sys.file_upload where file_id = ? and created_by = ? and device_id is not distinct from ? for update",
                        (rs, rowNum) -> uploadSession(rs),
                        fileId,
                        current.id(),
                        current.deviceId())
                .stream()
                .findFirst()
                .filter(session -> session.expiresAt().isAfter(OffsetDateTime.now(clock)))
                .orElseThrow(() -> new BizException(FileErrors.UPLOAD_SESSION_NOT_FOUND));
    }

    private UploadSession uploadSession(java.sql.ResultSet rs) throws java.sql.SQLException {
        java.sql.Array receivedArray = rs.getArray("received");
        List<Integer> received;
        if (receivedArray == null) {
            received = List.of();
        } else {
            Integer[] values = (Integer[]) receivedArray.getArray();
            received = Arrays.stream(values).sorted().toList();
        }
        return new UploadSession(
                rs.getObject("file_id", UUID.class),
                rs.getObject("created_by", UUID.class),
                rs.getString("category"),
                rs.getString("original_name"),
                rs.getLong("total_size"),
                rs.getInt("chunk_size"),
                rs.getString("expected_sha256").trim(),
                rs.getString("volume_code"),
                received,
                rs.getString("temp_path"),
                rs.getString("status"),
                rs.getObject("expires_at", OffsetDateTime.class),
                rs.getObject("device_id", UUID.class));
    }

    private FileUploadSessionView view(UploadSession session) {
        return new FileUploadSessionView(
                session.fileId(), session.chunkSize(), session.received(), session.expiresAt());
    }

    private boolean sameRequest(UploadSession session, FileUploadInitRequest request) {
        return session.category().equals(request.category())
                && session.originalName().equals(safeName(request.originalName()))
                && session.totalSize() == request.totalSize()
                && session.expectedSha256().equalsIgnoreCase(request.expectedSha256())
                && (request.deviceId() == null || request.deviceId().equals(session.deviceId()));
    }

    private FileInfo completedFileInfo(UUID fileId, UUID uploaderId) {
        return jdbcTemplate
                .query(
                        "select o.id, o.original_name, o.category, b.mime_type from sys.file_object o join sys.file_blob b on b.id = o.blob_id where o.id = ? and o.uploader_id = ? and o.status in ('TEMP', 'ACTIVE')",
                        (rs, rowNum) ->
                                new FileInfo(
                                        rs.getObject("id", UUID.class),
                                        rs.getString("original_name"),
                                        rs.getString("mime_type"),
                                        rs.getString("category"),
                                        "/api/v1/file/files/"
                                                + rs.getObject("id", UUID.class)
                                                + "/thumbnail"),
                        fileId,
                        uploaderId)
                .stream()
                .findFirst()
                .orElseThrow(() -> new BizException(FileErrors.UPLOAD_SESSION_NOT_FOUND));
    }

    private Path sessionDirectory(UploadSession session, boolean writable) {
        Path root =
                writable
                        ? fileService.writableVolumeRoot(session.volumeCode())
                        : fileService.volumeRoot(session.volumeCode());
        return FileService.safePath(root, session.tempPath());
    }

    private static boolean sameBytes(Path path, byte[] content) {
        try {
            return Files.isRegularFile(path) && Arrays.equals(Files.readAllBytes(path), content);
        } catch (IOException exception) {
            return false;
        }
    }

    private static int chunkCount(long totalSize, int chunkSize) {
        return Math.toIntExact((totalSize + chunkSize - 1) / chunkSize);
    }

    private static String chunkName(int number) {
        return String.format(java.util.Locale.ROOT, "chunk-%08d.part", number);
    }

    private static String safeName(String value) {
        return Path.of(value).getFileName().toString();
    }

    private static MessageDigest sha256Digest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("JDK 不支持 SHA-256", exception);
        }
    }

    private static void deleteDirectory(Path directory) {
        if (!Files.exists(directory)) {
            return;
        }
        try (var paths = Files.walk(directory)) {
            paths.sorted(java.util.Comparator.reverseOrder())
                    .forEach(FileUploadService::deletePath);
        } catch (IOException ignored) {
            // 清理任务会再次删除过期会话的临时目录。
        }
    }

    private static void deletePath(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException ignored) {
            // 清理任务会再次删除过期会话的临时目录。
        }
    }

    private record CategoryVolume(String volumeCode, int maxSizeMb) {}

    private record UploadSession(
            UUID fileId,
            UUID ownerId,
            String category,
            String originalName,
            long totalSize,
            int chunkSize,
            String expectedSha256,
            String volumeCode,
            List<Integer> received,
            String tempPath,
            String status,
            OffsetDateTime expiresAt,
            UUID deviceId) {}
}
