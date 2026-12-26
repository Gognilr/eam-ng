package com.plant.eam.file.app;

import com.plant.eam.common.api.BizException;
import com.plant.eam.file.domain.FileErrors;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;

@Service
public class FileMaintenanceService {

    private static final int UPLOAD_BATCH_SIZE = 100;
    private static final RowMapper<ExpiredUpload> UPLOAD_PATH =
            (rs, rowNum) ->
                    new ExpiredUpload(
                            rs.getObject("file_id", UUID.class),
                            rs.getString("volume_code"),
                            rs.getString("temp_path"));

    // 仅影响历史目录重试的起点；重启可安全从头扫描。
    private volatile UUID retryAfterFileId;
    private final JdbcTemplate jdbcTemplate;
    private final Clock clock;

    public FileMaintenanceService(JdbcTemplate jdbcTemplate, Clock clock) {
        this.jdbcTemplate = jdbcTemplate;
        this.clock = clock;
    }

    public void expireUploads() {
        OffsetDateTime now = OffsetDateTime.now(clock);
        UUID after = retryAfterFileId;
        List<ExpiredUpload> retries =
                jdbcTemplate.query(
                        """
                        select file_id, volume_code, temp_path from sys.file_upload
                        where status = 'EXPIRED' and expires_at <= ?
                          and (cast(? as uuid) is null or file_id > ?)
                        order by file_id limit ?
                        """,
                        UPLOAD_PATH,
                        now,
                        after,
                        after,
                        UPLOAD_BATCH_SIZE);
        // 先原子认领新到期的会话，再清理分片；并发完成的会话不会出现在返回集中。
        List<ExpiredUpload> expired =
                jdbcTemplate.query(
                        """
                        with due as (
                            select file_id from sys.file_upload
                            where status = 'UPLOADING' and expires_at <= ?
                            order by expires_at, file_id limit ? for update skip locked
                        )
                        update sys.file_upload u set status = 'EXPIRED', updated_at = ?,
                            updated_by = null, version = u.version + 1
                        from due where u.file_id = due.file_id
                        returning u.file_id, u.volume_code, u.temp_path
                        """,
                        UPLOAD_PATH,
                        now,
                        UPLOAD_BATCH_SIZE,
                        now);
        for (ExpiredUpload upload : expired) {
            deleteVolumePath(upload.volumeCode(), upload.tempPath());
        }
        for (ExpiredUpload retry : retries) {
            deleteVolumePath(retry.volumeCode(), retry.tempPath());
        }
        retryAfterFileId = retries.size() == UPLOAD_BATCH_SIZE ? retries.getLast().fileId() : null;
    }

    public void expireTemporaryFiles() {
        OffsetDateTime expiry = OffsetDateTime.now(clock).minusHours(24);
        List<ExpiredObject> objects =
                jdbcTemplate.query(
                        "select id, blob_id from sys.file_object where status = 'TEMP' and created_at <= ? order by created_at limit 100",
                        (rs, rowNum) ->
                                new ExpiredObject(
                                        rs.getObject("id", UUID.class),
                                        rs.getObject("blob_id", UUID.class)),
                        expiry);
        OffsetDateTime now = OffsetDateTime.now(clock);
        for (ExpiredObject object : objects) {
            jdbcTemplate.update(
                    "update sys.file_object set status = 'EXPIRED', updated_at = ?, updated_by = null, version = version + 1 where id = ? and status = 'TEMP'",
                    now,
                    object.id());
        }
        purgeUnreferencedBlobs();
    }

    private void purgeUnreferencedBlobs() {
        List<BlobContent> blobs =
                jdbcTemplate.query(
                        "select b.id, b.volume_code, b.rel_path, b.thumb_volume_code, b.thumb_rel_path from sys.file_blob b where b.status <> 'PURGED' and not exists (select 1 from sys.file_object o where o.blob_id = b.id and o.status in ('TEMP', 'ACTIVE')) order by b.created_at limit 100",
                        (rs, rowNum) ->
                                new BlobContent(
                                        rs.getObject("id", UUID.class),
                                        rs.getString("volume_code"),
                                        rs.getString("rel_path"),
                                        rs.getString("thumb_volume_code"),
                                        rs.getString("thumb_rel_path")));
        for (BlobContent blob : blobs) {
            if (!deleteVolumePath(blob.volumeCode(), blob.relativePath())) {
                continue;
            }
            if (blob.thumbnailPath() != null
                    && !deleteVolumePath(blob.thumbnailVolumeCode(), blob.thumbnailPath())) {
                continue;
            }
            jdbcTemplate.update(
                    "update sys.file_blob set status = 'PURGED', updated_at = ?, updated_by = null, version = version + 1 where id = ? and status <> 'PURGED' and not exists (select 1 from sys.file_object o where o.blob_id = sys.file_blob.id and o.status in ('TEMP', 'ACTIVE'))",
                    OffsetDateTime.now(clock),
                    blob.id());
        }
    }

    private boolean deleteVolumePath(String volumeCode, String relativePath) {
        if (volumeCode == null || relativePath == null) {
            return true;
        }
        List<String> roots =
                jdbcTemplate.query(
                        "select root_path from sys.file_volume where code = ?",
                        (rs, rowNum) -> rs.getString(1),
                        volumeCode);
        if (roots.isEmpty()) {
            return false;
        }
        Path root;
        try {
            root = Path.of(roots.getFirst()).toAbsolutePath().normalize();
        } catch (RuntimeException exception) {
            return false;
        }
        Path path;
        try {
            path = FileService.safePath(root, relativePath);
        } catch (BizException exception) {
            if (exception.code().equals(FileErrors.RELATIVE_PATH_INVALID.code())) {
                return false;
            }
            throw exception;
        }
        try {
            if (Files.isDirectory(path)) {
                try (var paths = Files.walk(path)) {
                    paths.sorted(Comparator.reverseOrder()).forEach(FileMaintenanceService::delete);
                }
            } else {
                Files.deleteIfExists(path);
            }
            return true;
        } catch (IOException exception) {
            return false;
        }
    }

    private static void delete(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException ignored) {
            // 下次周期继续清理未删除的文件内容。
        }
    }

    private record ExpiredUpload(UUID fileId, String volumeCode, String tempPath) {}

    private record ExpiredObject(UUID id, UUID blobId) {}

    private record BlobContent(
            UUID id,
            String volumeCode,
            String relativePath,
            String thumbnailVolumeCode,
            String thumbnailPath) {}
}
