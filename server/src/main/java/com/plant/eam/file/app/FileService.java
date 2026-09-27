package com.plant.eam.file.app;

import com.plant.eam.authz.api.DataScopeChecker;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.Ids;
import com.plant.eam.common.web.BizException;
import com.plant.eam.config.api.ParamApi;
import com.plant.eam.file.api.FileApi;
import com.plant.eam.file.api.FileInfo;
import com.plant.eam.file.api.FilePayload;
import com.plant.eam.file.domain.FileErrors;
import com.plant.eam.file.spi.VirusScanner;
import com.plant.eam.iam.api.CurrentUser;
import com.plant.eam.iam.api.CurrentUserApi;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import net.coobird.thumbnailator.Thumbnails;
import org.apache.tika.Tika;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

@Service
public class FileService implements FileApi {

    private final JdbcTemplate jdbcTemplate;
    private final DataScopeChecker dataScopeChecker;
    private final CurrentUserApi currentUserApi;
    private final ParamApi paramApi;
    private final ObjectProvider<VirusScanner> virusScannerProvider;
    private final Ids ids;
    private final Clock clock;
    private final Path storageRoot;
    private final Tika tika = new Tika();

    public FileService(
            JdbcTemplate jdbcTemplate,
            DataScopeChecker dataScopeChecker,
            CurrentUserApi currentUserApi,
            ParamApi paramApi,
            ObjectProvider<VirusScanner> virusScannerProvider,
            Ids ids,
            Clock clock,
            @Value("${eam.file.storage-root}") String storageRoot) {
        this.jdbcTemplate = jdbcTemplate;
        this.dataScopeChecker = dataScopeChecker;
        this.currentUserApi = currentUserApi;
        this.paramApi = paramApi;
        this.virusScannerProvider = virusScannerProvider;
        this.ids = ids;
        this.clock = clock;
        this.storageRoot = Path.of(storageRoot).toAbsolutePath().normalize();
    }

    @Override
    @Transactional
    public FileInfo upload(MultipartFile file, String category) {
        if (file.isEmpty()) {
            throw new BizException(FileErrors.EMPTY_UPLOAD);
        }
        CategoryRule rule = categoryRule(category);
        long maxBytes = Math.multiplyExact((long) rule.maxSizeMb(), 1024L * 1024L);
        if (file.getSize() > maxBytes) {
            throw new BizException(FileErrors.FILE_TOO_LARGE);
        }
        byte[] content;
        try {
            content = file.getBytes();
        } catch (IOException exception) {
            throw new BizException(FileErrors.FILE_READ_FAILED);
        }
        String mimeType = tika.detect(content, file.getOriginalFilename());
        if (!rule.allowedTypes().contains(mimeType)) {
            throw new BizException(FileErrors.MEDIA_TYPE_NOT_ALLOWED);
        }
        String extension = extensionFor(mimeType);
        byte[] storedContent =
                mimeType.startsWith("image/")
                        ? compressImage(
                                content,
                                mimeType,
                                Math.min(
                                        rule.imageMaxEdge() == null
                                                ? Integer.MAX_VALUE
                                                : rule.imageMaxEdge(),
                                        paramApi.requiredInteger("file.image.max-edge")))
                        : content;
        String sha256 = sha256(storedContent);
        UUID blobId =
                findBlob(sha256)
                        .orElseGet(
                                () -> storeBlob(rule, storedContent, sha256, mimeType, extension));
        CurrentUser current = currentUserApi.current();
        UUID fileId = ids.newId();
        OffsetDateTime now = OffsetDateTime.now(clock);
        jdbcTemplate.update(
                "insert into sys.file_object (id, created_at, created_by, updated_at, updated_by, version, blob_id, category, original_name, ext, uploader_id, status) values (?, ?, ?, ?, ?, 0, ?, ?, ?, ?, ?, 'TEMP')",
                fileId,
                now,
                current.id(),
                now,
                current.id(),
                blobId,
                category,
                safeName(file.getOriginalFilename()),
                extension,
                current.id());
        return new FileInfo(
                fileId,
                safeName(file.getOriginalFilename()),
                mimeType,
                category,
                thumbnailUrl(fileId));
    }

    @Override
    @Transactional
    public void attach(UUID fileId, String docType, UUID docId, String category) {
        dataScopeChecker.requireWrite(docType, docId);
        CurrentUser current = currentUserApi.current();
        ObjectRef file =
                jdbcTemplate
                        .query(
                                "select id, uploader_id, category, status from sys.file_object where id = ?",
                                (rs, rowNum) ->
                                        new ObjectRef(
                                                rs.getObject("id", UUID.class),
                                                rs.getObject("uploader_id", UUID.class),
                                                rs.getString("category"),
                                                rs.getString("status")),
                                fileId)
                        .stream()
                        .findFirst()
                        .orElseThrow(() -> notFound());
        if (!current.id().equals(file.uploaderId()) || !"TEMP".equals(file.status())) {
            throw notFound();
        }
        if (!file.category().equals(category)) {
            throw new BizException(FileErrors.CATEGORY_MISMATCH);
        }
        OffsetDateTime now = OffsetDateTime.now(clock);
        jdbcTemplate.update(
                "insert into sys.file_ref (id, created_at, created_by, updated_at, updated_by, version, file_id, doc_type, doc_id, category, sort, removed) values (?, ?, ?, ?, ?, 0, ?, ?, ?, ?, 0, false)",
                ids.newId(),
                now,
                current.id(),
                now,
                current.id(),
                fileId,
                docType,
                docId,
                category);
        jdbcTemplate.update(
                "update sys.file_object set status = 'ACTIVE', updated_at = ?, updated_by = ?, version = version + 1 where id = ?",
                now,
                current.id(),
                fileId);
    }

    @Override
    @Transactional(readOnly = true)
    public List<FileInfo> forDocument(String docType, UUID docId) {
        dataScopeChecker.requireRead(docType, docId);
        return jdbcTemplate.query(
                "select o.id, o.original_name, o.category, b.mime_type from sys.file_ref r join sys.file_object o on o.id = r.file_id join sys.file_blob b on b.id = o.blob_id where r.doc_type = ? and r.doc_id = ? and r.removed = false order by r.sort, r.created_at",
                (rs, rowNum) ->
                        new FileInfo(
                                rs.getObject("id", UUID.class),
                                rs.getString("original_name"),
                                rs.getString("mime_type"),
                                rs.getString("category"),
                                thumbnailUrl(rs.getObject("id", UUID.class))),
                docType,
                docId);
    }

    @Override
    @Transactional(readOnly = true)
    public FilePayload content(UUID fileId, boolean thumbnail) {
        CurrentUser current = currentUserApi.current();
        List<FileObject> matches =
                jdbcTemplate.query(
                        "select o.id, o.uploader_id, o.original_name, b.mime_type, b.volume_code, b.rel_path, b.thumb_rel_path, r.doc_type, r.doc_id from sys.file_object o join sys.file_blob b on b.id = o.blob_id left join sys.file_ref r on r.file_id = o.id and r.removed = false where o.id = ? and o.status = 'ACTIVE'",
                        (rs, rowNum) ->
                                new FileObject(
                                        rs.getObject("id", UUID.class),
                                        rs.getObject("uploader_id", UUID.class),
                                        rs.getString("original_name"),
                                        rs.getString("mime_type"),
                                        rs.getString("volume_code"),
                                        rs.getString("rel_path"),
                                        rs.getString("thumb_rel_path"),
                                        rs.getString("doc_type"),
                                        rs.getObject("doc_id", UUID.class)),
                        fileId);
        if (matches.isEmpty()) {
            throw notFound();
        }
        boolean allowed = false;
        for (FileObject file : matches) {
            if (file.docType() != null) {
                try {
                    dataScopeChecker.requireRead(file.docType(), file.docId());
                    allowed = true;
                    break;
                } catch (BizException exception) {
                    if (exception.status() != CommonErrors.NOT_FOUND.status()) {
                        throw exception;
                    }
                }
            } else if (current.id().equals(file.uploaderId())) {
                allowed = true;
                break;
            }
        }
        if (!allowed) {
            throw notFound();
        }
        FileObject file = matches.getFirst();
        String relative = thumbnail ? file.thumbnailPath() : file.relativePath();
        if (relative == null) {
            throw notFound();
        }
        Path path = safePath(volumeRoot(file.volumeCode()), relative);
        try {
            return new FilePayload(
                    Files.readAllBytes(path),
                    thumbnail ? "image/jpeg" : file.mimeType(),
                    file.originalName());
        } catch (IOException exception) {
            throw new BizException(FileErrors.CONTENT_NOT_FOUND);
        }
    }

    private UUID storeBlob(
            CategoryRule rule, byte[] content, String sha256, String mimeType, String extension) {
        UUID id = ids.newId();
        Path root = volumeRoot(rule.volumeCode());
        LocalDate today = LocalDate.ofInstant(clock.instant(), ZoneId.of("Asia/Shanghai"));
        String relative =
                rule.pathPattern()
                        .replace("{yyyy}", Integer.toString(today.getYear()))
                        .replace("{MM}", String.format("%02d", today.getMonthValue()))
                        .replace("{blobId}", id.toString())
                        .replace("{ext}", extension);
        String thumbnailRelative = null;
        int width = 0;
        int height = 0;
        Path path = safePath(root, relative);
        try {
            Files.createDirectories(path.getParent());
            Files.write(path, content);
            VirusScanner scanner = virusScannerProvider.getIfAvailable();
            if (scanner == null
                    && Boolean.parseBoolean(paramApi.requiredValue("file.av.required"))) {
                throw new BizException(FileErrors.VIRUS_SCANNER_UNAVAILABLE);
            }
            if (scanner != null) {
                scanner.scan(path);
            }
            if (rule.thumbnail() && mimeType.startsWith("image/")) {
                Path relativePath = Path.of(relative);
                String baseName = relativePath.getFileName().toString();
                int extensionIndex = baseName.lastIndexOf('.');
                String thumbName =
                        (extensionIndex < 0 ? baseName : baseName.substring(0, extensionIndex))
                                + "-thumb.jpg";
                thumbnailRelative =
                        (relativePath.getParent() == null
                                        ? Path.of(thumbName)
                                        : relativePath.getParent().resolve(thumbName))
                                .toString();
                Path thumbnail = safePath(root, thumbnailRelative);
                Files.createDirectories(thumbnail.getParent());
                try (ByteArrayOutputStream output = new ByteArrayOutputStream()) {
                    Thumbnails.of(new ByteArrayInputStream(content))
                            .size(
                                    paramApi.requiredInteger("file.thumbnail.max-edge"),
                                    paramApi.requiredInteger("file.thumbnail.max-edge"))
                            .outputFormat("jpg")
                            .toOutputStream(output);
                    Files.write(thumbnail, output.toByteArray());
                }
                java.awt.image.BufferedImage image =
                        javax.imageio.ImageIO.read(new ByteArrayInputStream(content));
                if (image != null) {
                    width = image.getWidth();
                    height = image.getHeight();
                }
            }
        } catch (IOException exception) {
            throw new BizException(FileErrors.FILE_SAVE_FAILED);
        }
        OffsetDateTime now = OffsetDateTime.now(clock);
        jdbcTemplate.update(
                "insert into sys.file_blob (id, created_at, updated_at, version, sha256, size_bytes, mime_type, volume_code, rel_path, thumb_rel_path, width, height, encrypted, status) values (?, ?, ?, 0, ?, ?, ?, ?, ?, ?, ?, ?, false, 'ACTIVE') on conflict (sha256) do nothing",
                id,
                now,
                now,
                sha256,
                content.length,
                mimeType,
                rule.volumeCode(),
                relative.replace('\\', '/'),
                thumbnailRelative,
                width == 0 ? null : width,
                height == 0 ? null : height);
        return findBlob(sha256).orElse(id);
    }

    private CategoryRule categoryRule(String category) {
        return jdbcTemplate
                .query(
                        "select volume_code, path_pattern, max_size_mb, allowed_types, thumbnail, image_max_edge from sys.file_category_rule where category = ?",
                        (rs, rowNum) ->
                                new CategoryRule(
                                        rs.getString("volume_code"),
                                        rs.getString("path_pattern"),
                                        rs.getInt("max_size_mb"),
                                        stringArray(rs.getArray("allowed_types")),
                                        rs.getBoolean("thumbnail"),
                                        rs.getObject("image_max_edge", Integer.class)),
                        category)
                .stream()
                .findFirst()
                .orElseThrow(() -> new BizException(FileErrors.CATEGORY_NOT_CONFIGURED));
    }

    private Path volumeRoot(String volumeCode) {
        String configuredRoot =
                jdbcTemplate.queryForObject(
                        "select root_path from sys.file_volume where code = ? and status = 'ONLINE'",
                        String.class,
                        volumeCode);
        Path root = Path.of(configuredRoot).toAbsolutePath().normalize();
        if (!root.startsWith(storageRoot) && !root.equals(storageRoot)) {
            throw new BizException(FileErrors.STORAGE_PATH_INVALID);
        }
        return root;
    }

    private static Path safePath(Path root, String relative) {
        Path path = root.resolve(relative).normalize();
        if (!path.startsWith(root)) {
            throw new BizException(FileErrors.RELATIVE_PATH_INVALID);
        }
        return path;
    }

    private Optional<UUID> findBlob(String sha256) {
        return jdbcTemplate
                .query(
                        "select id from sys.file_blob where sha256 = ?",
                        (rs, rowNum) -> rs.getObject(1, UUID.class),
                        sha256)
                .stream()
                .findFirst();
    }

    private static List<String> stringArray(java.sql.Array array) {
        if (array == null) {
            return List.of();
        }
        try {
            Object[] values = (Object[]) array.getArray();
            List<String> result = new ArrayList<>(values.length);
            for (Object value : values) {
                result.add(value.toString());
            }
            return List.copyOf(result);
        } catch (java.sql.SQLException exception) {
            throw new IllegalStateException("读取文件分类配置失败", exception);
        }
    }

    private String thumbnailUrl(UUID id) {
        return "/api/v1/file/files/" + id + "/thumbnail";
    }

    private static String sha256(byte[] content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        } catch (java.security.NoSuchAlgorithmException exception) {
            throw new IllegalStateException("JDK 不支持 SHA-256", exception);
        }
    }

    private static byte[] compressImage(byte[] content, String mimeType, int maxEdge) {
        try (ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            Thumbnails.of(new ByteArrayInputStream(content))
                    .size(maxEdge, maxEdge)
                    .outputFormat(extensionFor(mimeType))
                    .toOutputStream(output);
            return output.toByteArray();
        } catch (IOException exception) {
            throw new BizException(FileErrors.IMAGE_PROCESSING_FAILED);
        }
    }

    private static String extensionFor(String mimeType) {
        return switch (mimeType) {
            case "image/jpeg" -> "jpg";
            case "image/png" -> "png";
            case "image/webp" -> "webp";
            default -> "bin";
        };
    }

    private static String safeName(String name) {
        if (name == null || name.isBlank()) {
            return "upload.bin";
        }
        return Path.of(name).getFileName().toString();
    }

    private static BizException notFound() {
        return new BizException(CommonErrors.NOT_FOUND);
    }

    private record CategoryRule(
            String volumeCode,
            String pathPattern,
            int maxSizeMb,
            List<String> allowedTypes,
            boolean thumbnail,
            Integer imageMaxEdge) {}

    private record ObjectRef(UUID id, UUID uploaderId, String category, String status) {}

    private record FileObject(
            UUID id,
            UUID uploaderId,
            String originalName,
            String mimeType,
            String volumeCode,
            String relativePath,
            String thumbnailPath,
            String docType,
            UUID docId) {}
}
