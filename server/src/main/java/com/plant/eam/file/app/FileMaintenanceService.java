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
import org.springframework.stereotype.Service;

@Service
public class FileMaintenanceService {

    private final JdbcTemplate jdbcTemplate;
    private final Clock clock;

    public FileMaintenanceService(JdbcTemplate jdbcTemplate, Clock clock) {
        this.jdbcTemplate = jdbcTemplate;
        this.clock = clock;
    }

    public void expireUploads() {
        OffsetDateTime now = OffsetDateTime.now(clock);
        List<ExpiredUpload> uploads =
                jdbcTemplate.query(
                        "select file_id, volume_code, temp_path from sys.file_upload where status in ('UPLOADING', 'EXPIRED') and expires_at <= ? order by expires_at limit 100",
                        (rs, rowNum) ->
                                new ExpiredUpload(
                                        rs.getObject("file_id", UUID.class),
                                        rs.getString("volume_code"),
                                        rs.getString("temp_path")),
                        now);
        for (ExpiredUpload upload : uploads) {
            jdbcTemplate.update(
                    "update sys.file_upload set status = 'EXPIRED', updated_at = ?, updated_by = null, version = version + 1 where file_id = ? and status = 'UPLOADING'",
                    now,
                    upload.fileId());
            deleteVolumePath(upload.volumeCode(), upload.tempPath());
        }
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
