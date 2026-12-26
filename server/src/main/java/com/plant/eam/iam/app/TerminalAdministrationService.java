package com.plant.eam.iam.app;

import com.plant.eam.audit.api.AuditApi;
import com.plant.eam.audit.api.AuditCommand;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.Ids;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.api.SensitiveFieldApi;
import com.plant.eam.config.api.ParamApi;
import com.plant.eam.iam.api.CurrentUser;
import com.plant.eam.iam.api.CurrentUserApi;
import com.plant.eam.iam.api.UserQueryApi;
import com.plant.eam.iam.api.UserRef;
import com.plant.eam.iam.domain.IamErrors;
import com.plant.eam.iam.security.TerminalContext;
import com.plant.eam.iam.security.TerminalContextAccess;
import com.plant.eam.org.api.OrgQueryApi;
import com.plant.eam.org.api.OrgUnitRef;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Manages registered terminal metadata and its non-destructive lifecycle. */
@Service
public class TerminalAdministrationService {

    private static final Pattern DEVICE_NO = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,39}");
    private static final int DEVICE_NAME_MAX_LENGTH =
            100; // hardcode-ok: iam_device.name varchar(100) 存储限制
    private static final SecureRandom RANDOM = new SecureRandom();

    private final JdbcTemplate jdbc;
    private final OrgQueryApi organizations;
    private final UserQueryApi users;
    private final SensitiveFieldApi sensitiveFields;
    private final ParamApi parameters;
    private final CurrentUserApi currentUser;
    private final AuditApi audit;
    private final Clock clock;
    private final Ids ids;
    private final String enrollmentBaseUrl;

    public TerminalAdministrationService(
            JdbcTemplate jdbc,
            OrgQueryApi organizations,
            UserQueryApi users,
            SensitiveFieldApi sensitiveFields,
            ParamApi parameters,
            CurrentUserApi currentUser,
            AuditApi audit,
            Clock clock,
            Ids ids,
            @Value("${eam.security.enrollment-base-url:}") String enrollmentBaseUrl) {
        this.jdbc = jdbc;
        this.organizations = organizations;
        this.users = users;
        this.sensitiveFields = sensitiveFields;
        this.parameters = parameters;
        this.currentUser = currentUser;
        this.audit = audit;
        this.clock = clock;
        this.ids = ids;
        this.enrollmentBaseUrl = enrollmentBaseUrl;
    }

    @Transactional(readOnly = true)
    public List<DeviceView> list() {
        return jdbc.query(
                "select id, device_no, name, device_kind, mode, owner_org_id, owner_user_id, model, android_version, app_version, nfc_supported, status, enrolled_at, last_seen_at, last_sync_at, version, remark from sys.iam_device order by device_no, id",
                this::deviceView);
    }

    @Transactional(readOnly = true)
    public DeviceView get(UUID deviceId) {
        return device(deviceId).view();
    }

    @Transactional
    public DeviceView register(RegisterDevice command) {
        validateIdentity(command.deviceNo(), command.name(), command.deviceKind(), command.mode());
        validateOwner(
                command.deviceKind(), command.mode(), command.ownerOrgId(), command.ownerUserId());
        CurrentUser actor = currentUser.current();
        OffsetDateTime now = OffsetDateTime.now(clock);
        UUID id = ids.newId();
        jdbc.update(
                "insert into sys.iam_device (id, created_at, created_by, updated_at, updated_by, version, device_no, name, device_kind, mode, owner_org_id, owner_user_id, model, android_version, nfc_supported, status, remark) values (?, ?, ?, ?, ?, 0, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'PENDING_ENROLL', ?)",
                id,
                now,
                actor.id(),
                now,
                actor.id(),
                command.deviceNo(),
                command.name(),
                command.deviceKind(),
                command.mode(),
                command.ownerOrgId(),
                command.ownerUserId(),
                command.model(),
                command.androidVersion(),
                command.nfcSupported(),
                command.remark());
        record(actor.id(), actor.username(), id, "iam.device.register", "登记移动终端", Map.of());
        return device(id).view();
    }

    @Transactional
    public DeviceView update(UUID deviceId, UpdateDevice command) {
        validateOptionalText(command.name(), 100);
        validateOptionalText(command.model(), 100);
        validateOptionalText(command.androidVersion(), 20);
        validateOptionalText(command.remark(), 200);
        DeviceRow current = lockDevice(deviceId);
        if (current.version() != command.version())
            throw new BizException(CommonErrors.VERSION_CONFLICT);
        CurrentUser actor = currentUser.current();
        OffsetDateTime now = OffsetDateTime.now(clock);
        int updated =
                jdbc.update(
                        "update sys.iam_device set name = ?, model = ?, android_version = ?, nfc_supported = ?, remark = ?, updated_at = ?, updated_by = ?, version = version + 1 where id = ? and version = ?",
                        command.name(),
                        command.model(),
                        command.androidVersion(),
                        command.nfcSupported(),
                        command.remark(),
                        now,
                        actor.id(),
                        deviceId,
                        command.version());
        if (updated != 1) throw new BizException(CommonErrors.VERSION_CONFLICT);
        record(
                actor.id(),
                actor.username(),
                deviceId,
                "iam.device.update",
                "维护终端描述信息",
                Map.of("version", command.version()));
        return device(deviceId).view();
    }

    @Transactional(readOnly = true)
    public List<CertificateView> certificates(UUID deviceId) {
        device(deviceId);
        return jdbc.query(
                "select serial_no, fingerprint, subject, not_before, not_after, status, revoked_at, revoke_reason from sys.iam_device_cert where device_id = ? order by created_at desc, id desc",
                (rs, rowNum) ->
                        new CertificateView(
                                rs.getString("serial_no"),
                                rs.getString("fingerprint"),
                                rs.getString("subject"),
                                rs.getObject("not_before", OffsetDateTime.class),
                                rs.getObject("not_after", OffsetDateTime.class),
                                rs.getString("status"),
                                rs.getObject("revoked_at", OffsetDateTime.class),
                                rs.getString("revoke_reason")),
                deviceId);
    }

    @Transactional
    public EnrollmentCode issueEnrollmentCode(UUID deviceId, IssueEnrollmentCode command) {
        DeviceRow device = lockDevice(deviceId);
        if (device.version() != command.version())
            throw new BizException(CommonErrors.VERSION_CONFLICT);
        if (!"PENDING_ENROLL".equals(device.status())) {
            throw new BizException(IamErrors.DEVICE_STATE_CONFLICT);
        }
        int validHours = parameters.requiredInteger("iam.device.enroll-code-hours");
        if (validHours < 1) throw new IllegalStateException("终端注册码有效时长参数必须为正整数");
        String code = newCode();
        String codeHash = sensitiveFields.protect(code).hash();
        if (codeHash == null || codeHash.isBlank()) {
            throw new IllegalStateException("敏感字段保护服务未返回可用摘要");
        }
        String payload = EnrollmentCodePayload.build(enrollmentBaseUrl, code);
        OffsetDateTime now = OffsetDateTime.now(clock);
        OffsetDateTime expiresAt = now.plusHours(validHours);
        CurrentUser actor = currentUser.current();
        int updated =
                jdbc.update(
                        "update sys.iam_device set enroll_code_hmac = ?, enroll_expires_at = ?, updated_at = ?, updated_by = ?, version = version + 1 where id = ? and status = 'PENDING_ENROLL' and version = ?",
                        codeHash,
                        expiresAt,
                        now,
                        actor.id(),
                        deviceId,
                        command.version());
        if (updated != 1) throw new BizException(CommonErrors.VERSION_CONFLICT);
        record(
                actor.id(),
                actor.username(),
                deviceId,
                "iam.device.enroll-code",
                "生成一次性终端注册码",
                Map.of("expiresAt", expiresAt.toString()));
        return new EnrollmentCode(payload, expiresAt, command.version() + 1);
    }

    @Transactional
    public void disable(UUID deviceId, VersionCommand command) {
        DeviceRow device = lockDevice(deviceId);
        requireVersion(device, command.version());
        if (!("PENDING_ENROLL".equals(device.status()) || "ACTIVE".equals(device.status()))) {
            throw new BizException(IamErrors.DEVICE_STATE_CONFLICT);
        }
        CurrentUser actor = currentUser.current();
        OffsetDateTime now = OffsetDateTime.now(clock);
        int updated =
                jdbc.update(
                        "update sys.iam_device set status = 'DISABLED', enroll_code_hmac = null, enroll_expires_at = null, updated_at = ?, updated_by = ?, version = version + 1 where id = ? and version = ?",
                        now,
                        actor.id(),
                        deviceId,
                        command.version());
        if (updated != 1) throw new BizException(CommonErrors.VERSION_CONFLICT);
        revokeActiveCredentials(deviceId, now, actor.id(), "DEVICE_DISABLED");
        record(
                actor.id(),
                actor.username(),
                deviceId,
                "iam.device.disable",
                "停用移动终端",
                Map.of("version", command.version()));
    }

    @Transactional
    public void requestWipe(UUID deviceId, VersionCommand command) {
        DeviceRow device = lockDevice(deviceId);
        requireVersion(device, command.version());
        if (!("ACTIVE".equals(device.status()) || "DISABLED".equals(device.status()))) {
            throw new BizException(IamErrors.DEVICE_STATE_CONFLICT);
        }
        CurrentUser actor = currentUser.current();
        OffsetDateTime now = OffsetDateTime.now(clock);
        int updated =
                jdbc.update(
                        "update sys.iam_device set status = 'WIPE_PENDING', wipe_requested_at = ?, updated_at = ?, updated_by = ?, version = version + 1 where id = ? and version = ?",
                        now,
                        now,
                        actor.id(),
                        deviceId,
                        command.version());
        if (updated != 1) throw new BizException(CommonErrors.VERSION_CONFLICT);
        jdbc.update(
                "update sys.iam_app_token set revoked_at = ?, revoke_reason = 'DEVICE_WIPE_PENDING', updated_at = ?, version = version + 1 where device_id = ? and revoked_at is null",
                now,
                now,
                deviceId);
        record(
                actor.id(),
                actor.username(),
                deviceId,
                "iam.device.wipe",
                "请求终端清除本地数据",
                Map.of("version", command.version()));
    }

    @Transactional
    public void confirmWiped() {
        TerminalContext terminal = TerminalContextAccess.current();
        DeviceRow device = lockDevice(terminal.deviceId());
        if (!"WIPE_PENDING".equals(terminal.status())) {
            throw new BizException(IamErrors.DEVICE_CERT_INVALID);
        }
        OffsetDateTime now = OffsetDateTime.now(clock);
        // Q-633：只有撤证前已通过过滤器的同一次确认能在等待设备锁后读到既有结果。
        if ("WIPED".equals(device.status())
                && Boolean.TRUE.equals(
                        jdbc.queryForObject(
                                "select exists (select 1 from sys.iam_device_cert c join sys.iam_device d on d.id=c.device_id where c.device_id=? and c.fingerprint=? and c.status='REVOKED' and c.revoke_reason='DEVICE_WIPED' and c.revoked_at=d.wiped_at and c.not_before<=? and c.not_after>?)",
                                Boolean.class,
                                terminal.deviceId(),
                                terminal.fingerprint(),
                                now,
                                now))) return;
        if (!"WIPE_PENDING".equals(device.status()))
            throw new BizException(IamErrors.DEVICE_STATE_CONFLICT);
        if (jdbc.query(
                                "select id from sys.iam_device_cert where device_id=? and fingerprint=? and status='VALID' and revoked_at is null and not_before<=? and not_after>? for update",
                                (rs, n) -> rs.getObject(1, UUID.class),
                                terminal.deviceId(),
                                terminal.fingerprint(),
                                now,
                                now)
                        .size()
                != 1) {
            throw new BizException(IamErrors.DEVICE_CERT_INVALID);
        }
        int updated =
                jdbc.update(
                        "update sys.iam_device set status = 'WIPED', wiped_at = ?, updated_at = ?, version = version + 1 where id = ? and status = 'WIPE_PENDING' and version = ?",
                        now,
                        now,
                        terminal.deviceId(),
                        device.version());
        if (updated != 1) throw new BizException(CommonErrors.VERSION_CONFLICT);
        revokeActiveCredentials(terminal.deviceId(), now, null, "DEVICE_WIPED");
        record(
                null,
                terminal.deviceNo(),
                terminal.deviceId(),
                "iam.device.wiped",
                "终端确认已清除本地数据",
                Map.of());
    }

    private void validateOwner(String kind, String mode, UUID ownerOrgId, UUID ownerUserId) {
        boolean kindModeValid =
                ("EX_PAD".equals(kind) && "SHARED".equals(mode))
                        || ("EX_PHONE".equals(kind)
                                && ("SHARED".equals(mode) || "PERSONAL".equals(mode)))
                        || ("PHONE".equals(kind) && "PERSONAL".equals(mode));
        if (!kindModeValid) throw new BizException(CommonErrors.VALIDATION_FAILED);
        if ("SHARED".equals(mode)) {
            if (ownerOrgId == null || ownerUserId != null) {
                throw new BizException(CommonErrors.VALIDATION_FAILED);
            }
            OrgUnitRef unit = organizations.unit(ownerOrgId);
            if (!"ACTIVE".equals(unit.status())) throw new BizException(CommonErrors.NOT_FOUND);
        } else {
            if (ownerUserId == null || ownerOrgId != null) {
                throw new BizException(CommonErrors.VALIDATION_FAILED);
            }
            UserRef user = users.user(ownerUserId).filter(UserRef::active).orElse(null);
            if (user == null) throw new BizException(CommonErrors.NOT_FOUND);
        }
    }

    private void validateIdentity(String deviceNo, String name, String kind, String mode) {
        if (deviceNo == null
                || !DEVICE_NO.matcher(deviceNo).matches()
                || name == null
                || name.isBlank()
                || name.length() > DEVICE_NAME_MAX_LENGTH
                || !List.of("EX_PAD", "EX_PHONE", "PHONE").contains(kind)
                || !List.of("SHARED", "PERSONAL").contains(mode)) {
            throw new BizException(CommonErrors.VALIDATION_FAILED);
        }
    }

    private void validateOptionalText(String value, int maximumLength) {
        if (value != null && value.length() > maximumLength) {
            throw new BizException(CommonErrors.VALIDATION_FAILED);
        }
    }

    private DeviceRow device(UUID deviceId) {
        return jdbc
                .query(
                        "select id, device_no, name, device_kind, mode, owner_org_id, owner_user_id, model, android_version, app_version, nfc_supported, status, enrolled_at, last_seen_at, last_sync_at, version, remark from sys.iam_device where id = ?",
                        this::deviceRow,
                        deviceId)
                .stream()
                .findFirst()
                .orElseThrow(() -> new BizException(CommonErrors.NOT_FOUND));
    }

    private DeviceRow lockDevice(UUID deviceId) {
        return jdbc
                .query(
                        "select id, device_no, name, device_kind, mode, owner_org_id, owner_user_id, model, android_version, app_version, nfc_supported, status, enrolled_at, last_seen_at, last_sync_at, version, remark from sys.iam_device where id = ? for update",
                        this::deviceRow,
                        deviceId)
                .stream()
                .findFirst()
                .orElseThrow(() -> new BizException(CommonErrors.NOT_FOUND));
    }

    private void requireVersion(DeviceRow device, int version) {
        if (device.version() != version) throw new BizException(CommonErrors.VERSION_CONFLICT);
    }

    private void revokeActiveCredentials(
            UUID deviceId, OffsetDateTime now, UUID actorId, String reason) {
        jdbc.update(
                "update sys.iam_device_cert set status = 'REVOKED', revoked_at = ?, revoke_reason = ?, updated_at = ?, updated_by = ?, version = version + 1 where device_id = ? and status = 'VALID'",
                now,
                reason,
                now,
                actorId,
                deviceId);
        jdbc.update(
                "update sys.iam_app_token set revoked_at = ?, revoke_reason = ?, updated_at = ?, updated_by = ?, version = version + 1 where device_id = ? and revoked_at is null",
                now,
                reason,
                now,
                actorId,
                deviceId);
    }

    private void record(
            UUID actorId,
            String actorName,
            UUID deviceId,
            String action,
            String summary,
            Map<String, Object> detail) {
        audit.log(
                new AuditCommand(
                        "SECURITY",
                        action,
                        "iam",
                        "IAM_DEVICE",
                        deviceId,
                        actorId,
                        actorName,
                        summary,
                        detail));
    }

    private DeviceView deviceView(java.sql.ResultSet rs, int rowNum) throws java.sql.SQLException {
        return deviceRow(rs, rowNum).view();
    }

    private DeviceRow deviceRow(java.sql.ResultSet rs, int rowNum) throws java.sql.SQLException {
        return new DeviceRow(
                rs.getObject("id", UUID.class),
                rs.getString("device_no"),
                rs.getString("name"),
                rs.getString("device_kind"),
                rs.getString("mode"),
                rs.getObject("owner_org_id", UUID.class),
                rs.getObject("owner_user_id", UUID.class),
                rs.getString("model"),
                rs.getString("android_version"),
                rs.getString("app_version"),
                rs.getBoolean("nfc_supported"),
                rs.getString("status"),
                rs.getObject("enrolled_at", OffsetDateTime.class),
                rs.getObject("last_seen_at", OffsetDateTime.class),
                rs.getObject("last_sync_at", OffsetDateTime.class),
                rs.getInt("version"),
                rs.getString("remark"));
    }

    private String newCode() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    public record RegisterDevice(
            String deviceNo,
            String name,
            String deviceKind,
            String mode,
            UUID ownerOrgId,
            UUID ownerUserId,
            String model,
            String androidVersion,
            boolean nfcSupported,
            String remark) {}

    public record UpdateDevice(
            int version,
            String name,
            String model,
            String androidVersion,
            boolean nfcSupported,
            String remark) {}

    public record VersionCommand(int version) {}

    public record IssueEnrollmentCode(int version) {}

    public record EnrollmentCode(String payload, OffsetDateTime expiresAt, int version) {}

    public record DeviceView(
            UUID id,
            String deviceNo,
            String name,
            String deviceKind,
            String mode,
            UUID ownerOrgId,
            UUID ownerUserId,
            String model,
            String androidVersion,
            String appVersion,
            boolean nfcSupported,
            String status,
            OffsetDateTime enrolledAt,
            OffsetDateTime lastSeenAt,
            OffsetDateTime lastSyncAt,
            int version,
            String remark) {}

    public record CertificateView(
            String serialNo,
            String fingerprint,
            String subject,
            OffsetDateTime notBefore,
            OffsetDateTime notAfter,
            String status,
            OffsetDateTime revokedAt,
            String revokeReason) {}

    private record DeviceRow(
            UUID id,
            String deviceNo,
            String name,
            String deviceKind,
            String mode,
            UUID ownerOrgId,
            UUID ownerUserId,
            String model,
            String androidVersion,
            String appVersion,
            boolean nfcSupported,
            String status,
            OffsetDateTime enrolledAt,
            OffsetDateTime lastSeenAt,
            OffsetDateTime lastSyncAt,
            int version,
            String remark) {
        DeviceView view() {
            return new DeviceView(
                    id,
                    deviceNo,
                    name,
                    deviceKind,
                    mode,
                    ownerOrgId,
                    ownerUserId,
                    model,
                    androidVersion,
                    appVersion,
                    nfcSupported,
                    status,
                    enrolledAt,
                    lastSeenAt,
                    lastSyncAt,
                    version,
                    remark);
        }
    }
}
