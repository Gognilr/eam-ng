package com.plant.eam.file.app;

import com.plant.eam.audit.spi.SignatureFilePort;
import com.plant.eam.authz.api.DataScopeChecker;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.file.api.FilePayload;
import com.plant.eam.iam.api.CurrentUserApi;
import java.io.ByteArrayInputStream;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.HexFormat;
import java.util.UUID;
import java.util.zip.GZIPInputStream;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

@Component
class SignatureFileAdapter implements SignatureFilePort {
    private final FileService files;
    private final JdbcTemplate jdbc;
    private final CurrentUserApi users;
    private final DataScopeChecker scopes;
    private final Clock clock;
    private final ObjectMapper json;

    SignatureFileAdapter(
            FileService files,
            JdbcTemplate jdbc,
            CurrentUserApi users,
            DataScopeChecker scopes,
            Clock clock,
            ObjectMapper json) {
        this.files = files;
        this.jdbc = jdbc;
        this.users = users;
        this.scopes = scopes;
        this.clock = clock;
        this.json = json;
    }

    @Transactional
    public Ink bindLive(UUID image, UUID data, String type, UUID id) {
        if (image.equals(data)) throw missing();
        files.attach(image, type, id, "SIGNATURE");
        files.attach(data, type, id, "SIGNATURE_DATA");
        requirePng(files.content(image, false));
        validateInk(files.content(data, false));
        return new Ink(image, data, inkHash(data));
    }

    @Transactional
    public Ink bindSample(UUID image, UUID person, String type, UUID id) {
        requireSelf(person);
        scopes.requireWrite(type, id);
        Integer count =
                jdbc.queryForObject(
                        "select count(*) from sys.file_ref r join sys.file_object o on o.id = r.file_id where r.file_id = ? and r.doc_type = 'ORG_PERSON' and r.doc_id = ? and r.category = 'SIGNATURE' and r.removed = false and o.status = 'ACTIVE'",
                        Integer.class,
                        image,
                        person);
        if (count == null || count != 1) throw missing();
        var now = OffsetDateTime.now(clock);
        var user = users.current();
        jdbc.update(
                "insert into sys.file_ref(id,created_at,created_by,updated_at,updated_by,file_id,doc_type,doc_id,category,sort,removed,version) values(uuidv7(),?,?,?,?,?,?,?,'SIGNATURE',0,false,0)",
                now,
                user.id(),
                now,
                user.id(),
                image,
                type,
                id);
        // Q-187：按已授权单据读取本人签名样，不要求组织人员读取范围。
        requirePng(files.content(image, false));
        return new Ink(image, null, null);
    }

    @Transactional(readOnly = true)
    public String inkHash(UUID id) {
        var payload = files.content(id, false);
        validateInk(payload);
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(payload.content()));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException("JDK 不支持 SHA-256", e);
        }
    }

    @Transactional
    public void bindOwnSample(UUID image, UUID person) {
        requireSelf(person);
        var user = users.current();
        // Q-678、Q-634：锁定本人临时签名图，激活前校验，不能依赖未建立的人员引用读取。
        var locked =
                jdbc.queryForList(
                        "select id from sys.file_object where id = ? and uploader_id = ? and category = 'SIGNATURE' and status = 'TEMP' for update",
                        UUID.class,
                        image,
                        user.id());
        if (locked.size() != 1) throw missing();
        requirePng(files.uploaded(image));
        var now = OffsetDateTime.now(clock);
        int changed =
                jdbc.update(
                        "update sys.file_object set status = 'ACTIVE',updated_at = ?,updated_by = ?,version = version + 1 where id = ? and uploader_id = ? and category = 'SIGNATURE' and status = 'TEMP'",
                        now,
                        user.id(),
                        image,
                        user.id());
        if (changed != 1) throw missing();
        jdbc.update(
                "update sys.file_ref set removed = true,updated_at = ?,updated_by = ?,version = version + 1 where doc_type = 'ORG_PERSON' and doc_id = ? and category = 'SIGNATURE' and removed = false",
                now,
                user.id(),
                person);
        jdbc.update(
                "insert into sys.file_ref(id,created_at,created_by,updated_at,updated_by,file_id,doc_type,doc_id,category,sort,removed,version) values(uuidv7(),?,?,?,?,?,'ORG_PERSON',?,'SIGNATURE',0,false,0)",
                now,
                user.id(),
                now,
                user.id(),
                image,
                person);
    }

    private void requireSelf(UUID person) {
        if (person == null || !person.equals(users.current().personId())) throw missing();
    }

    private void requirePng(FilePayload payload) {
        try {
            if (!"image/png".equals(payload.mimeType())
                    || javax.imageio.ImageIO.read(new ByteArrayInputStream(payload.content()))
                            == null) throw missing();
        } catch (java.io.IOException e) {
            throw missing();
        }
    }

    private void validateInk(FilePayload payload) {
        if (!"application/gzip".equals(payload.mimeType())) throw missing();
        Integer mb =
                jdbc.queryForObject(
                        "select max_size_mb from sys.file_category_rule where category = 'SIGNATURE_DATA'",
                        Integer.class);
        if (mb == null || mb <= 0) throw missing();
        // hardcode-ok: MiB 字节换算及边界探测用一字节，不是业务策略。
        int limit = Math.toIntExact(Math.multiplyExact((long) mb, 1024L * 1024L));
        try (var gzip = new GZIPInputStream(new ByteArrayInputStream(payload.content()))) {
            byte[] bytes = gzip.readNBytes(Math.addExact(limit, 1));
            if (bytes.length > limit) throw missing();
            var strokes = json.readTree(bytes).path("strokes");
            if (!strokes.isArray() || strokes.isEmpty()) throw missing();
            for (var stroke : strokes) {
                if (!stroke.isArray() || stroke.isEmpty()) throw missing();
                double previous = 0;
                for (var point : stroke) {
                    for (String key : new String[] {"x", "y", "t"}) {
                        var value = point.path(key);
                        if (!value.isNumber() || !Double.isFinite(value.asDouble()))
                            throw missing();
                    }
                    double time = point.path("t").asDouble();
                    if (time < previous) throw missing();
                    previous = time;
                    if (point.has("pressure")
                            && (!point.path("pressure").isNumber()
                                    || !Double.isFinite(point.path("pressure").asDouble())))
                        throw missing();
                }
            }
        } catch (java.io.IOException | tools.jackson.core.JacksonException e) {
            throw missing();
        }
    }

    private BizException missing() {
        return new BizException(CommonErrors.NOT_FOUND);
    }
}
