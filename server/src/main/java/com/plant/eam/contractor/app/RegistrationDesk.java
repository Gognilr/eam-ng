package com.plant.eam.contractor.app;

import static com.plant.eam.contractor.app.ContractorAccess.*;

import com.plant.eam.approval.api.*;
import com.plant.eam.audit.api.*;
import com.plant.eam.authz.api.*;
import com.plant.eam.common.*;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.api.FileContentApi;
import com.plant.eam.common.api.SensitiveFieldApi;
import com.plant.eam.common.security.*;
import com.plant.eam.config.api.*;
import com.plant.eam.file.api.*;
import com.plant.eam.iam.api.*;
import com.plant.eam.knowledge.api.*;
import com.plant.eam.notify.api.*;
import com.plant.eam.org.api.*;
import com.plant.eam.rule.api.*;
import jakarta.validation.constraints.*;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional
@NoDataScope(reason = "仅原告知、原授权终端与本人见证，核对单位范围和人员配对，密文不进入普通文件接口")
public class RegistrationDesk {
    private static final int MAX_IMAGE_TEXT_LENGTH = 4 * 1024 * 1024;
    private static final int IMAGE_HEADER_BYTES = 32;
    private static final int MAX_IMAGE_EDGE = 1920;
    private static final int DARK_PIXEL_CUTOFF = 96;
    private static final int MIN_CONTRAST_PIXELS = 16;

    private final ContractorAccess gate;
    private final JdbcTemplate db;
    private final CoursewareApi courses;
    private final SensitiveFieldApi cipher;
    private final FileContentApi binary;

    public RegistrationDesk(
            ContractorAccess gate,
            JdbcTemplate db,
            CoursewareApi courses,
            SensitiveFieldApi cipher,
            FileContentApi binary) {
        this.gate = gate;
        this.db = db;
        this.courses = courses;
        this.cipher = cipher;
        this.binary = binary;
    }

    public record ConsentForm(
            @NotNull UUID companyId, @NotNull UUID noticeId, @NotBlank String ink) {
        public String toString() {
            return "受控签名";
        }
    }

    public record Registration(
            @NotNull UUID consentId,
            @NotBlank @Size(max = 50) String name,
            @NotBlank String identity,
            @NotBlank String phone,
            @NotBlank String photo) {
        public String toString() {
            return "实名档案";
        }
    }

    public record IdentityCheck(@NotBlank String identity) {
        public String toString() {
            return "考生核身";
        }
    }

    public record Portrait(String photo) {
        public String toString() {
            return "受控影像";
        }
    }

    public record TerminalRights(boolean enroll, boolean proctor) {}

    public TerminalRights rights() {
        gate.device();
        var base = gate.has("company:view") && gate.has("person:view");
        return new TerminalRights(
                base && gate.has("person:edit"), base && gate.has("exam:proctor"));
    }

    public List<CoursewareApi.Course> notices() {
        gate.require("person:edit");
        gate.device();
        return courses.notices();
    }

    static byte[] image(String encoded, boolean ink) {
        valid(encoded != null && encoded.length() <= MAX_IMAGE_TEXT_LENGTH);
        byte[] data;
        try {
            data = Base64.getDecoder().decode(encoded);
        } catch (IllegalArgumentException e) {
            throw new BizException(CommonErrors.BAD_REQUEST);
        }
        valid(data.length > IMAGE_HEADER_BYTES);
        try (var input =
                new javax.imageio.stream.MemoryCacheImageInputStream(
                        new java.io.ByteArrayInputStream(data))) {
            var readers = javax.imageio.ImageIO.getImageReaders(input);
            valid(readers.hasNext());
            var reader = readers.next();
            try {
                valid((ink ? "png" : "jpeg").equalsIgnoreCase(reader.getFormatName()));
                reader.setInput(input);
                valid(
                        reader.getWidth(0) <= MAX_IMAGE_EDGE
                                && reader.getHeight(0) <= MAX_IMAGE_EDGE);
                var bitmap = reader.read(0);
                int dark = 0, light = 0;
                for (int y = 0; y < bitmap.getHeight(); y++)
                    for (int x = 0; x < bitmap.getWidth(); x++) {
                        int pixel = bitmap.getRGB(x, y);
                        if ((pixel >>> 24) > 0) {
                            if ((pixel & 255) < DARK_PIXEL_CUTOFF) dark++;
                            else light++;
                        }
                    }
                valid(dark > MIN_CONTRAST_PIXELS && light > MIN_CONTRAST_PIXELS);
            } finally {
                reader.dispose();
            }
        } catch (java.io.IOException e) {
            throw new BizException(CommonErrors.BAD_REQUEST);
        }
        return data;
    }

    public UUID consent(ConsentForm input) {
        UUID user = gate.require("person:edit");
        var device = gate.device();
        gate.company(input.companyId(), true);
        var original = courses.notice(input.noticeId());
        var id =
                db.queryForObject(
                        """
            insert into contractor.consent(company_id,notice_id,notice,ink,device_id,created_by) values(?,?,?,?,?,?) returning id
            """,
                        UUID.class,
                        input.companyId(),
                        original.id(),
                        original.body(),
                        binary.encrypt(image(input.ink(), true)),
                        device,
                        user);
        gate.log("consent.signed", id);
        return id;
    }

    static String identity(String value) {
        String normalized = value.strip().toUpperCase(Locale.ROOT);
        valid(normalized.matches("[0-9]{17}[0-9X]"));
        return normalized;
    }

    public UUID enroll(Registration form) {
        var actor = gate.require("person:edit");
        gate.require("person:view");
        var device = gate.device();
        var consent =
                db
                        .queryForList(
                                """
            select company_id,notice_id,used_at from contractor.consent
            where id=? and device_id=? and created_by=? for update
            """,
                                form.consentId(),
                                device,
                                actor)
                        .stream()
                        .findFirst()
                        .orElseThrow(ContractorAccess::absent);
        UUID id = (UUID) consent.get("company_id");
        gate.company(id, true);
        var personal = cipher.protect(identity(form.identity()));
        if (consent.get("used_at") != null) {
            var row =
                    db
                            .queryForList(
                                    """
                    select id,phone_cipher,face from contractor.ext_person
                    where company_id=? and consent_id=? and identity_hash=? and name=? and face is not null
                    """,
                                    id,
                                    form.consentId(),
                                    personal.hash(),
                                    form.name())
                            .stream()
                            .findFirst()
                            .orElseThrow(ContractorAccess::conflict);
            if (!form.phone().equals(cipher.decrypt((String) row.get("phone_cipher")))
                    || !Arrays.equals(
                            binary.decrypt((byte[]) row.get("face")), image(form.photo(), false)))
                throw conflict();
            return (UUID) row.get("id");
        }
        courses.notice((UUID) consent.get("notice_id"));
        var key =
                db
                        .query(
                                """
            insert into contractor.ext_person(company_id,consent_id,name,identity_hash,identity_cipher,identity_mask,phone_cipher,face,created_by)
            values(?,?,?,?,?,?,?,?,?) on conflict do nothing returning id
            """,
                                (r, n) -> r.getObject(1, UUID.class),
                                id,
                                form.consentId(),
                                form.name(),
                                personal.hash(),
                                personal.encrypted(),
                                personal.masked(),
                                cipher.protect(form.phone()).encrypted(),
                                binary.encrypt(image(form.photo(), false)),
                                actor)
                        .stream()
                        .findFirst()
                        .orElseThrow(ContractorAccess::conflict);
        db.update(
                "update contractor.consent set used_at=?,version=version+1 where id=?",
                gate.now(),
                form.consentId());
        gate.log("person.created", key);
        return key;
    }

    public Portrait verify(UUID id, IdentityCheck input) {
        gate.require("exam:proctor");
        gate.device();
        gate.person(id, false);
        var hash = cipher.protect(identity(input.identity())).hash();
        var data =
                db
                        .query(
                                "select face from contractor.ext_person where id=? and identity_hash=? and face is not null and consent_id is not null",
                                (r, n) -> r.getBytes(1),
                                id,
                                hash)
                        .stream()
                        .findFirst()
                        .orElseThrow(ContractorAccess::absent);
        gate.log("exam.identity", id);
        return new Portrait(Base64.getEncoder().encodeToString(binary.decrypt(data)));
    }
}
