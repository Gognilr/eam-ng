package com.plant.eam.file.app;

import com.plant.eam.authz.api.DataScopeChecker;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.Ids;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.api.FileContentApi;
import com.plant.eam.config.api.ParamApi;
import com.plant.eam.file.api.FileApi;
import com.plant.eam.file.api.FileInfo;
import com.plant.eam.file.api.FilePayload;
import com.plant.eam.file.domain.FileErrors;
import com.plant.eam.file.spi.BusinessFileOwnerProvider;
import com.plant.eam.file.spi.PrivateFileOwnerProvider;
import com.plant.eam.file.spi.VirusScanner;
import com.plant.eam.iam.api.CurrentUser;
import com.plant.eam.iam.api.CurrentUserApi;
import com.plant.eam.org.spi.OrgPersonAttachmentPort;
import com.plant.eam.org.spi.OrgQualificationAttachmentPort;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import net.coobird.thumbnailator.Thumbnails;
import org.apache.tika.Tika;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.multipart.MultipartFile;

@Service
public class FileService
        implements FileApi, OrgQualificationAttachmentPort, OrgPersonAttachmentPort {

    private final JdbcTemplate jdbcTemplate;
    private final NamedParameterJdbcTemplate namedJdbcTemplate;
    private final DataScopeChecker dataScopeChecker;
    private final CurrentUserApi currentUserApi;
    private final ParamApi paramApi;
    private final FileSecurityAuditService fileSecurityAuditService;
    private final ObjectProvider<VirusScanner> virusScannerProvider;
    private final Ids ids;
    private final FileContentApi fileContentCipher;
    private final Clock clock;
    private final List<PrivateFileOwnerProvider> privateOwners;
    private final List<BusinessFileOwnerProvider> businessOwners;
    private final Tika tika = new Tika();

    public FileService(
            JdbcTemplate jdbcTemplate,
            DataScopeChecker dataScopeChecker,
            CurrentUserApi currentUserApi,
            ParamApi paramApi,
            FileSecurityAuditService fileSecurityAuditService,
            ObjectProvider<VirusScanner> virusScannerProvider,
            Ids ids,
            FileContentApi fileContentCipher,
            Clock clock,
            List<PrivateFileOwnerProvider> privateOwners,
            List<BusinessFileOwnerProvider> businessOwners) {
        this.jdbcTemplate = jdbcTemplate;
        this.namedJdbcTemplate = new NamedParameterJdbcTemplate(jdbcTemplate);
        this.dataScopeChecker = dataScopeChecker;
        this.currentUserApi = currentUserApi;
        this.paramApi = paramApi;
        this.fileSecurityAuditService = fileSecurityAuditService;
        this.virusScannerProvider = virusScannerProvider;
        this.ids = ids;
        this.fileContentCipher = fileContentCipher;
        this.clock = clock;
        this.privateOwners = privateOwners;
        this.businessOwners = List.copyOf(businessOwners);
    }

    @Override
    @Transactional
    public FileInfo upload(MultipartFile file, String category) {
        if (file.isEmpty()) {
            throw new BizException(FileErrors.EMPTY_UPLOAD);
        }
        byte[] content;
        try {
            content = file.getBytes();
        } catch (IOException exception) {
            throw new BizException(FileErrors.FILE_READ_FAILED);
        }
        return uploadBytes(content, file.getOriginalFilename(), category, ids.newId(), null, null);
    }

    @Transactional
    public FileInfo uploadBytes(
            byte[] content,
            String originalName,
            String category,
            UUID fileId,
            UUID deviceId,
            String fixedVolumeCode) {
        if (content.length == 0) {
            throw new BizException(FileErrors.EMPTY_UPLOAD);
        }
        CategoryRule configuredRule = categoryRule(category);
        CategoryRule rule =
                fixedVolumeCode == null
                        ? configuredRule
                        : new CategoryRule(
                                fixedVolumeCode,
                                configuredRule.pathPattern(),
                                configuredRule.maxSizeMb(),
                                configuredRule.allowedTypes(),
                                configuredRule.thumbnail(),
                                configuredRule.encrypt(),
                                configuredRule.imageMaxEdge());
        long maxBytes = Math.multiplyExact((long) rule.maxSizeMb(), 1024L * 1024L);
        if (content.length > maxBytes) {
            throw new BizException(FileErrors.FILE_TOO_LARGE);
        }
        String safeName = safeName(originalName);
        String mimeType = tika.detect(content, safeName);
        if (!rule.allowedTypes().contains(mimeType)) {
            throw new BizException(FileErrors.MEDIA_TYPE_NOT_ALLOWED);
        }
        String extension = extensionFor(mimeType);
        scanUpload(rule, content, extension);
        byte[] storedContent =
                (mimeType.startsWith("image/") && !mimeType.equals("image/vnd.dwg"))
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
                findBlob(sha256, rule.encrypt())
                        .orElseGet(
                                () -> storeBlob(rule, storedContent, sha256, mimeType, extension));
        CurrentUser current = currentUserApi.current();
        OffsetDateTime now = OffsetDateTime.now(clock);
        jdbcTemplate.update(
                "insert into sys.file_object (id, created_at, created_by, updated_at, updated_by, version, blob_id, category, original_name, ext, uploader_id, device_id, status) values (?, ?, ?, ?, ?, 0, ?, ?, ?, ?, ?, ?, 'TEMP')",
                fileId,
                now,
                current.id(),
                now,
                current.id(),
                blobId,
                category,
                safeName,
                extension,
                current.id(),
                deviceId);
        return new FileInfo(fileId, safeName, mimeType, category, thumbnailUrl(fileId));
    }

    @Transactional
    public UUID storeConfigPackage(byte[] content, String fileName) {
        FileInfo file = upload(new ConfigPackageMultipartFile(content, fileName), "PACKAGE");
        CurrentUser current = currentUserApi.current();
        OffsetDateTime now = OffsetDateTime.now(clock);
        int activated =
                jdbcTemplate.update(
                        "update sys.file_object set status = 'ACTIVE', updated_at = ?, updated_by = ?, version = version + 1 where id = ? and category = 'PACKAGE' and uploader_id = ? and status = 'TEMP'",
                        now,
                        current.id(),
                        file.id(),
                        current.id());
        if (activated != 1) {
            throw notFound();
        }
        return file.id();
    }

    @Transactional(readOnly = true)
    public byte[] readConfigPackage(UUID fileId) {
        CurrentUser current = currentUserApi.current();
        FileObject file =
                jdbcTemplate
                        .query(
                                "select o.id, o.uploader_id, o.original_name, b.mime_type, b.volume_code, b.rel_path, b.thumb_rel_path, b.thumb_volume_code, b.encrypted, b.status as blob_status, v.status as volume_status, v.name as volume_name, null::varchar as doc_type, null::uuid as doc_id from sys.file_object o join sys.file_blob b on b.id = o.blob_id join sys.file_volume v on v.code = b.volume_code where o.id = ? and o.category = 'PACKAGE' and o.status in ('TEMP', 'ACTIVE') and o.uploader_id = ?",
                                (rs, rowNum) ->
                                        new FileObject(
                                                rs.getObject("id", UUID.class),
                                                rs.getObject("uploader_id", UUID.class),
                                                rs.getString("original_name"),
                                                rs.getString("mime_type"),
                                                rs.getString("volume_code"),
                                                rs.getString("rel_path"),
                                                rs.getString("thumb_rel_path"),
                                                rs.getString("thumb_volume_code"),
                                                rs.getBoolean("encrypted"),
                                                rs.getString("blob_status"),
                                                rs.getString("volume_status"),
                                                rs.getString("volume_name"),
                                                rs.getString("doc_type"),
                                                rs.getObject("doc_id", UUID.class)),
                                fileId,
                                current.id())
                        .stream()
                        .findFirst()
                        .orElseThrow(FileService::notFound);
        return readContent(file, false).content();
    }

    @Override
    @Transactional
    public void attach(UUID fileId, String docType, UUID docId, String category) {
        dataScopeChecker.requireWrite(docType, docId);
        attachAuthorized(fileId, docType, docId, category);
    }

    @Override
    @Transactional
    public void attachPrivate(UUID fileId, String docType, UUID docId, String category) {
        var owners = privateOwners.stream().filter(p -> docType.equals(p.docType())).toList();
        if (owners.size() != 1
                || !owners.getFirst().canAccess(currentUserApi.current().id(), docId))
            throw notFound();
        attachAuthorized(fileId, docType, docId, category);
    }

    private void attachAuthorized(UUID fileId, String docType, UUID docId, String category) {
        CurrentUser current = currentUserApi.current();
        ObjectRef file =
                jdbcTemplate
                        .query(
                                "select id, uploader_id, category, status from sys.file_object where id = ? for update",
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
    @Transactional
    public void attach(UUID qualificationId, List<UUID> fileIds) {
        CurrentUser current = currentUserApi.current();
        if (!current.permissions().contains("sys:qual:edit")) {
            throw new AccessDeniedException("无权维护人员资格附件");
        }
        for (UUID fileId : new LinkedHashSet<>(fileIds)) {
            ObjectRef file =
                    jdbcTemplate
                            .query(
                                    "select id, uploader_id, category, status from sys.file_object where id = ? for update",
                                    (rs, rowNum) ->
                                            new ObjectRef(
                                                    rs.getObject("id", UUID.class),
                                                    rs.getObject("uploader_id", UUID.class),
                                                    rs.getString("category"),
                                                    rs.getString("status")),
                                    fileId)
                            .stream()
                            .findFirst()
                            .orElseThrow(FileService::notFound);
            if (!current.id().equals(file.uploaderId()) || !"TEMP".equals(file.status())) {
                throw notFound();
            }
            OffsetDateTime now = OffsetDateTime.now(clock);
            jdbcTemplate.update(
                    "insert into sys.file_ref (id, created_at, created_by, updated_at, updated_by, version, file_id, doc_type, doc_id, category, sort, removed) values (?, ?, ?, ?, ?, 0, ?, 'ORG_QUAL', ?, ?, 0, false)",
                    ids.newId(),
                    now,
                    current.id(),
                    now,
                    current.id(),
                    fileId,
                    qualificationId,
                    file.category());
            jdbcTemplate.update(
                    "update sys.file_object set status = 'ACTIVE', updated_at = ?, updated_by = ?, version = version + 1 where id = ?",
                    now,
                    current.id(),
                    fileId);
        }
    }

    @Override
    @Transactional
    public void replace(UUID personId, UUID photoFileId, UUID signatureSampleFileId) {
        CurrentUser current = currentUserApi.current();
        if (!current.permissions().contains("sys:person:edit")) {
            throw new AccessDeniedException("无权维护人员照片和签名样本");
        }
        dataScopeChecker.requireWrite("ORG_PERSON", personId);
        if (photoFileId != null && photoFileId.equals(signatureSampleFileId)) {
            throw notFound();
        }

        List<PersonAttachmentRef> existing =
                jdbcTemplate.query(
                        "select id, file_id, category from sys.file_ref where doc_type = 'ORG_PERSON' and doc_id = ? and category in ('PHOTO', 'SIGNATURE') and removed = false for update",
                        (rs, rowNum) ->
                                new PersonAttachmentRef(
                                        rs.getObject("id", UUID.class),
                                        rs.getObject("file_id", UUID.class),
                                        rs.getString("category")),
                        personId);
        UUID currentPhoto =
                existing.stream()
                        .filter(reference -> "PHOTO".equals(reference.category()))
                        .map(PersonAttachmentRef::fileId)
                        .findFirst()
                        .orElse(null);
        UUID currentSignature =
                existing.stream()
                        .filter(reference -> "SIGNATURE".equals(reference.category()))
                        .map(PersonAttachmentRef::fileId)
                        .findFirst()
                        .orElse(null);
        validateNewPersonAttachment(photoFileId, currentPhoto, "PHOTO", current);
        validateNewPersonAttachment(signatureSampleFileId, currentSignature, "SIGNATURE", current);

        OffsetDateTime now = OffsetDateTime.now(clock);
        for (PersonAttachmentRef reference : existing) {
            UUID requested =
                    "PHOTO".equals(reference.category()) ? photoFileId : signatureSampleFileId;
            if (!reference.fileId().equals(requested)) {
                jdbcTemplate.update(
                        "update sys.file_ref set removed = true, updated_at = ?, updated_by = ?, version = version + 1 where id = ? and removed = false",
                        now,
                        current.id(),
                        reference.id());
            }
        }
        attachPersonFileIfChanged(personId, photoFileId, currentPhoto, "PHOTO", current, now);
        attachPersonFileIfChanged(
                personId, signatureSampleFileId, currentSignature, "SIGNATURE", current, now);
    }

    private void validateNewPersonAttachment(
            UUID fileId, UUID currentFileId, String category, CurrentUser current) {
        if (fileId == null || fileId.equals(currentFileId)) {
            return;
        }
        ObjectRef file =
                jdbcTemplate
                        .query(
                                "select id, uploader_id, category, status from sys.file_object where id = ? for update",
                                (rs, rowNum) ->
                                        new ObjectRef(
                                                rs.getObject("id", UUID.class),
                                                rs.getObject("uploader_id", UUID.class),
                                                rs.getString("category"),
                                                rs.getString("status")),
                                fileId)
                        .stream()
                        .findFirst()
                        .orElseThrow(FileService::notFound);
        if (!current.id().equals(file.uploaderId())
                || !"TEMP".equals(file.status())
                || !category.equals(file.category())) {
            throw notFound();
        }
    }

    private void attachPersonFileIfChanged(
            UUID personId,
            UUID fileId,
            UUID currentFileId,
            String category,
            CurrentUser current,
            OffsetDateTime now) {
        if (fileId == null || fileId.equals(currentFileId)) {
            return;
        }
        jdbcTemplate.update(
                "insert into sys.file_ref (id, created_at, created_by, updated_at, updated_by, version, file_id, doc_type, doc_id, category, sort, removed) values (?, ?, ?, ?, ?, 0, ?, 'ORG_PERSON', ?, ?, 0, false)",
                ids.newId(),
                now,
                current.id(),
                now,
                current.id(),
                fileId,
                personId,
                category);
        int updated =
                jdbcTemplate.update(
                        "update sys.file_object set status = 'ACTIVE', updated_at = ?, updated_by = ?, version = version + 1 where id = ? and status = 'TEMP'",
                        now,
                        current.id(),
                        fileId);
        if (updated != 1) {
            throw notFound();
        }
    }

    @Override
    @Transactional(readOnly = true)
    public boolean hasAttachment(UUID qualificationId) {
        Boolean found =
                jdbcTemplate.queryForObject(
                        "select exists (select 1 from sys.file_ref where doc_type = 'ORG_QUAL' and doc_id = ? and removed = false)",
                        Boolean.class,
                        qualificationId);
        return Boolean.TRUE.equals(found);
    }

    @Override
    @Transactional(readOnly = true)
    public boolean allTemporaryFilesOwnedByCurrentUser(List<UUID> fileIds) {
        List<UUID> distinctFileIds = fileIds.stream().distinct().toList();
        if (distinctFileIds.isEmpty()) {
            return true;
        }
        CurrentUser current = currentUserApi.current();
        Integer ownedCount =
                namedJdbcTemplate.queryForObject(
                        "select count(*) from sys.file_object where id in (:fileIds) and uploader_id = :uploaderId and status = 'TEMP'",
                        new MapSqlParameterSource("fileIds", distinctFileIds)
                                .addValue("uploaderId", current.id()),
                        Integer.class);
        return ownedCount != null && ownedCount == distinctFileIds.size();
    }

    @Override
    @Transactional(readOnly = true)
    public List<FileInfo> forDocument(String docType, UUID docId) {
        var current = currentUserApi.current();
        var business = businessOwners.stream().filter(p -> docType.equals(p.docType())).toList();
        if (business.isEmpty()) dataScopeChecker.requireRead(docType, docId);
        else if (business.size() != 1
                || privateOwners.stream().anyMatch(p -> docType.equals(p.docType()))
                || !business.getFirst().canRead(current.id(), docId)
                || !current.id().equals(currentUserApi.current().id())) throw notFound();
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
                        "select o.id, o.uploader_id, o.original_name, b.mime_type, b.volume_code, b.rel_path, b.thumb_rel_path, b.thumb_volume_code, b.encrypted, b.status as blob_status, v.status as volume_status, v.name as volume_name, r.doc_type, r.doc_id from sys.file_object o join sys.file_blob b on b.id = o.blob_id join sys.file_volume v on v.code = b.volume_code left join sys.file_ref r on r.file_id = o.id and r.removed = false where o.id = ? and o.status = 'ACTIVE' and (r.file_id is not null or o.category = 'PACKAGE')",
                        (rs, rowNum) ->
                                new FileObject(
                                        rs.getObject("id", UUID.class),
                                        rs.getObject("uploader_id", UUID.class),
                                        rs.getString("original_name"),
                                        rs.getString("mime_type"),
                                        rs.getString("volume_code"),
                                        rs.getString("rel_path"),
                                        rs.getString("thumb_rel_path"),
                                        rs.getString("thumb_volume_code"),
                                        rs.getBoolean("encrypted"),
                                        rs.getString("blob_status"),
                                        rs.getString("volume_status"),
                                        rs.getString("volume_name"),
                                        rs.getString("doc_type"),
                                        rs.getObject("doc_id", UUID.class)),
                        fileId);
        if (matches.isEmpty()) {
            throw notFound();
        }
        boolean allowed = false;
        for (FileObject file : matches) {
            if (file.docType() != null) {
                var owners =
                        privateOwners.stream()
                                .filter(p -> file.docType().equals(p.docType()))
                                .toList();
                boolean readable = referenceReadable(file, current, owners);
                if (readable) {
                    allowed = true;
                    break;
                }
            } else if (current.id().equals(file.uploaderId())) {
                // Q-634：只有查询明确允许免绑定的配置包才可进入此分支。
                allowed = true;
                break;
            }
        }
        if (!allowed) {
            throw notFound();
        }
        return readContent(matches.getFirst(), thumbnail);
    }

    private boolean referenceReadable(
            FileObject file, CurrentUser current, List<PrivateFileOwnerProvider> privateMatches) {
        var business =
                businessOwners.stream().filter(p -> file.docType().equals(p.docType())).toList();
        boolean allowed;
        if (business.isEmpty())
            allowed =
                    privateMatches.isEmpty()
                            ? dataScopeChecker.canRead(file.docType(), file.docId())
                            : privateMatches.size() == 1
                                    && privateMatches
                                            .getFirst()
                                            .canAccess(current.id(), file.docId())
                                    && !privateMatches
                                            .getFirst()
                                            .blocksRead(current.id(), file.docId());
        else
            allowed =
                    privateMatches.isEmpty()
                            && business.size() == 1
                            && business.getFirst().canRead(current.id(), file.docId());
        return allowed && current.id().equals(currentUserApi.current().id());
    }

    @Override
    @Transactional(readOnly = true)
    public FilePayload uploaded(UUID fileId) {
        var matches =
                jdbcTemplate.query(
                        "select o.id, o.uploader_id, o.original_name, b.mime_type, b.volume_code, b.rel_path, b.thumb_rel_path, b.thumb_volume_code, b.encrypted, b.status as blob_status, v.status as volume_status, v.name as volume_name from sys.file_object o join sys.file_blob b on b.id=o.blob_id join sys.file_volume v on v.code=b.volume_code where o.id=? and o.uploader_id=? and o.status='TEMP'",
                        (rs, n) ->
                                new FileObject(
                                        rs.getObject("id", UUID.class),
                                        rs.getObject("uploader_id", UUID.class),
                                        rs.getString("original_name"),
                                        rs.getString("mime_type"),
                                        rs.getString("volume_code"),
                                        rs.getString("rel_path"),
                                        rs.getString("thumb_rel_path"),
                                        rs.getString("thumb_volume_code"),
                                        rs.getBoolean("encrypted"),
                                        rs.getString("blob_status"),
                                        rs.getString("volume_status"),
                                        rs.getString("volume_name"),
                                        null,
                                        null),
                        fileId,
                        currentUserApi.current().id());
        if (matches.size() != 1) throw notFound();
        return readContent(matches.getFirst(), false);
    }

    private FilePayload readContent(FileObject file, boolean thumbnail) {
        String relative = thumbnail ? file.thumbnailPath() : file.relativePath();
        if (relative == null) {
            throw notFound();
        }
        if (!thumbnail
                && "ARCHIVED".equals(file.blobStatus())
                && "OFFLINE".equals(file.volumeStatus())) {
            throw new BizException(
                    FileErrors.ARCHIVED_OFFLINE, file.volumeName(), file.volumeCode());
        }
        String volumeCode = thumbnail ? file.thumbnailVolumeCode() : file.volumeCode();
        if (volumeCode == null || "PURGED".equals(file.blobStatus())) {
            throw notFound();
        }
        Path path = safePath(volumeRoot(volumeCode), relative);
        try {
            byte[] content = Files.readAllBytes(path);
            if (file.encrypted()) {
                try {
                    content = fileContentCipher.decrypt(content);
                } catch (IllegalStateException exception) {
                    throw new BizException(FileErrors.FILE_CONTENT_DECRYPTION_FAILED);
                }
            }
            return new FilePayload(
                    content, thumbnail ? "image/jpeg" : file.mimeType(), file.originalName());
        } catch (IOException exception) {
            throw new BizException(FileErrors.CONTENT_NOT_FOUND);
        }
    }

    private UUID storeBlob(
            CategoryRule rule, byte[] content, String sha256, String mimeType, String extension) {
        UUID id = ids.newId();
        Path root = writableVolumeRoot(rule.volumeCode());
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
        var writes = new BlobWrites(id);
        TransactionSynchronizationManager.registerSynchronization(writes);
        try {
            Files.createDirectories(path.getParent());
            byte[] fileContent = content;
            if (rule.encrypt()) {
                try {
                    fileContent = fileContentCipher.encrypt(content);
                } catch (IllegalStateException exception) {
                    throw new BizException(FileErrors.FILE_CONTENT_ENCRYPTION_FAILED);
                }
            }
            writes.create(path, fileContent);
            if (rule.thumbnail()
                    && (mimeType.startsWith("image/") && !mimeType.equals("image/vnd.dwg"))) {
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
                    byte[] thumbnailContent = output.toByteArray();
                    if (rule.encrypt()) {
                        try {
                            thumbnailContent = fileContentCipher.encrypt(thumbnailContent);
                        } catch (IllegalStateException exception) {
                            throw new BizException(FileErrors.FILE_CONTENT_ENCRYPTION_FAILED);
                        }
                    }
                    writes.create(thumbnail, thumbnailContent);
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
        int inserted =
                jdbcTemplate.update(
                        "insert into sys.file_blob (id, created_at, updated_at, version, sha256, size_bytes, mime_type, volume_code, rel_path, thumb_volume_code, thumb_rel_path, width, height, encrypted, status) values (?, ?, ?, 0, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'ACTIVE') on conflict (sha256, encrypted) do nothing",
                        id,
                        now,
                        now,
                        sha256,
                        content.length,
                        mimeType,
                        rule.volumeCode(),
                        relative.replace('\\', '/'),
                        thumbnailRelative == null ? null : rule.volumeCode(),
                        thumbnailRelative,
                        width == 0 ? null : width,
                        height == 0 ? null : height,
                        rule.encrypt());
        writes.retained = inserted == 1;
        return writes.retained
                ? id
                : findBlob(sha256, rule.encrypt())
                        .orElseThrow(() -> new BizException(FileErrors.FILE_SAVE_FAILED));
    }

    // Q-634：只补偿本事务以 CREATE_NEW 创建的原件与缩略图，绝不清理复用的 blob。
    private static final class BlobWrites implements TransactionSynchronization {
        private final UUID id;
        private final java.util.List<Path> created = new java.util.ArrayList<>();
        private boolean retained;

        BlobWrites(UUID id) {
            this.id = id;
        }

        void create(Path path, byte[] bytes) throws IOException {
            try (var stream =
                    Files.newOutputStream(path, java.nio.file.StandardOpenOption.CREATE_NEW)) {
                created.add(path);
                stream.write(bytes);
            }
        }

        @Override
        public void afterCompletion(int status) {
            if (status == STATUS_UNKNOWN) {
                warn();
                return;
            }
            if (status == STATUS_COMMITTED && retained) return;
            for (Path path : created) {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException e) {
                    warn();
                }
            }
        }

        private void warn() {
            org.slf4j.LoggerFactory.getLogger(FileService.class).warn("文件存储结果待核对，内容编号 {}", id);
        }
    }

    private void scanUpload(CategoryRule rule, byte[] content, String extension) {
        VirusScanner scanner = virusScannerProvider.getIfAvailable();
        Path scanFile = null;
        try {
            if (scanner == null) {
                if (Boolean.parseBoolean(paramApi.requiredValue("file.av.required"))) {
                    throw new BizException(FileErrors.VIRUS_SCANNER_UNAVAILABLE);
                }
                return;
            }
            Path scanDirectory = writableVolumeRoot(rule.volumeCode());
            Files.createDirectories(scanDirectory);
            scanFile = Files.createTempFile(scanDirectory, ".eam-scan-", "." + extension);
            Files.write(scanFile, content);
            scanner.scan(scanFile);
        } catch (BizException exception) {
            fileSecurityAuditService.virusScanRejected(exception.code());
            throw exception;
        } catch (IOException exception) {
            throw new BizException(FileErrors.FILE_SAVE_FAILED);
        } finally {
            if (scanFile != null) {
                try {
                    Files.deleteIfExists(scanFile);
                } catch (IOException exception) {
                    throw new BizException(FileErrors.FILE_SAVE_FAILED);
                }
            }
        }
    }

    private CategoryRule categoryRule(String category) {
        return jdbcTemplate
                .query(
                        "select volume_code, path_pattern, max_size_mb, allowed_types, thumbnail, encrypt, image_max_edge from sys.file_category_rule where category = ?",
                        (rs, rowNum) ->
                                new CategoryRule(
                                        rs.getString("volume_code"),
                                        rs.getString("path_pattern"),
                                        rs.getInt("max_size_mb"),
                                        stringArray(rs.getArray("allowed_types")),
                                        rs.getBoolean("thumbnail"),
                                        rs.getBoolean("encrypt"),
                                        rs.getObject("image_max_edge", Integer.class)),
                        category)
                .stream()
                .findFirst()
                .orElseThrow(() -> new BizException(FileErrors.CATEGORY_NOT_CONFIGURED));
    }

    Path volumeRoot(String volumeCode) {
        return configuredVolumeRoot(volumeCode, false);
    }

    Path writableVolumeRoot(String volumeCode) {
        return configuredVolumeRoot(volumeCode, true);
    }

    private Path configuredVolumeRoot(String volumeCode, boolean writable) {
        List<VolumePath> volumes =
                jdbcTemplate.query(
                        "select root_path, status from sys.file_volume where code = ?",
                        (rs, rowNum) ->
                                new VolumePath(rs.getString("root_path"), rs.getString("status")),
                        volumeCode);
        if (volumes.isEmpty()) {
            throw new BizException(FileErrors.STORAGE_PATH_INVALID);
        }
        VolumePath volume = volumes.getFirst();
        if ("OFFLINE".equals(volume.status()) || (writable && !"ONLINE".equals(volume.status()))) {
            throw new BizException(FileErrors.STORAGE_PATH_INVALID);
        }
        return Path.of(volume.rootPath()).toAbsolutePath().normalize();
    }

    static Path safePath(Path root, String relative) {
        Path path = root.resolve(relative).normalize();
        if (!path.startsWith(root)) {
            throw new BizException(FileErrors.RELATIVE_PATH_INVALID);
        }
        return path;
    }

    private Optional<UUID> findBlob(String sha256, boolean encrypted) {
        return jdbcTemplate
                .query(
                        "select id from sys.file_blob where sha256 = ? and encrypted = ?",
                        (rs, rowNum) -> rs.getObject(1, UUID.class),
                        sha256,
                        encrypted)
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
            case "image/vnd.dwg", "application/acad", "application/x-dwg" -> "dwg";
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
            boolean encrypt,
            Integer imageMaxEdge) {}

    private record VolumePath(String rootPath, String status) {}

    private record ObjectRef(UUID id, UUID uploaderId, String category, String status) {}

    private record PersonAttachmentRef(UUID id, UUID fileId, String category) {}

    private record FileObject(
            UUID id,
            UUID uploaderId,
            String originalName,
            String mimeType,
            String volumeCode,
            String relativePath,
            String thumbnailPath,
            String thumbnailVolumeCode,
            boolean encrypted,
            String blobStatus,
            String volumeStatus,
            String volumeName,
            String docType,
            UUID docId) {}

    private static final class ConfigPackageMultipartFile implements MultipartFile {
        private final byte[] content;
        private final String fileName;

        private ConfigPackageMultipartFile(byte[] content, String fileName) {
            this.content = content.clone();
            this.fileName =
                    fileName == null || fileName.isBlank() ? "config-package.zip" : fileName;
        }

        @Override
        public String getName() {
            return "file";
        }

        @Override
        public String getOriginalFilename() {
            return fileName;
        }

        @Override
        public String getContentType() {
            return "application/zip";
        }

        @Override
        public boolean isEmpty() {
            return content.length == 0;
        }

        @Override
        public long getSize() {
            return content.length;
        }

        @Override
        public byte[] getBytes() {
            return content.clone();
        }

        @Override
        public InputStream getInputStream() {
            return new ByteArrayInputStream(content);
        }

        @Override
        public void transferTo(File destination) throws IOException {
            Files.write(destination.toPath(), content);
        }
    }
}
