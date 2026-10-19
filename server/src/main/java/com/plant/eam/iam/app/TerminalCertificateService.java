package com.plant.eam.iam.app;

import com.plant.eam.audit.api.AuditApi;
import com.plant.eam.audit.api.AuditCommand;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.Ids;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.api.SecretEnvelopeApi;
import com.plant.eam.common.api.SensitiveFieldApi;
import com.plant.eam.config.api.ParamApi;
import com.plant.eam.iam.api.CredentialVerificationApi;
import com.plant.eam.iam.api.CurrentUser;
import com.plant.eam.iam.api.CurrentUserApi;
import com.plant.eam.iam.domain.IamErrors;
import com.plant.eam.iam.security.TerminalContext;
import com.plant.eam.iam.security.TerminalContextAccess;
import java.security.cert.X509Certificate;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Imports the managed intermediate CA and issues certificates for registered terminals. */
@Service
public class TerminalCertificateService {

    private final JdbcTemplate jdbc;
    private final DeviceCertificateAuthority certificateAuthority;
    private final SecretEnvelopeApi secrets;
    private final SensitiveFieldApi secretsHashProvider;
    private final ParamApi parameters;
    private final CredentialVerificationApi credentialVerification;
    private final CurrentUserApi currentUser;
    private final AuditApi audit;
    private final Clock clock;
    private final Ids ids;
    private final String rootFingerprint;

    public TerminalCertificateService(
            JdbcTemplate jdbc,
            DeviceCertificateAuthority certificateAuthority,
            SecretEnvelopeApi secrets,
            SensitiveFieldApi secretsHashProvider,
            ParamApi parameters,
            CredentialVerificationApi credentialVerification,
            CurrentUserApi currentUser,
            AuditApi audit,
            Clock clock,
            Ids ids,
            @Value("${eam.security.iam-root-ca-sha256:}") String rootFingerprint) {
        this.jdbc = jdbc;
        this.certificateAuthority = certificateAuthority;
        this.secrets = secrets;
        this.secretsHashProvider = secretsHashProvider;
        this.parameters = parameters;
        this.credentialVerification = credentialVerification;
        this.currentUser = currentUser;
        this.audit = audit;
        this.clock = clock;
        this.ids = ids;
        this.rootFingerprint = rootFingerprint;
    }

    @Transactional(noRollbackFor = BizException.class)
    public CaView installActiveCa(ImportActiveCa command) {
        CurrentUser operator = currentUser.current();
        if (!credentialVerification.verifyCurrentPassword(command.currentPassword())) {
            record(
                    operator.id(),
                    operator.username(),
                    null,
                    "iam.ca.install",
                    "拒绝导入设备 CA：当前口令复核失败",
                    Map.of("outcome", "REJECTED"));
            throw new BizException(IamErrors.CURRENT_PASSWORD_INVALID);
        }
        Instant now = clock.instant();
        DeviceCertificateAuthority.ValidatedCa validated;
        try {
            validated =
                    certificateAuthority.validate(
                            command.certificatePem(),
                            command.chainPem(),
                            command.pkcs8PrivateKeyPem(),
                            rootFingerprint,
                            now);
        } catch (BizException exception) {
            record(
                    operator.id(),
                    operator.username(),
                    null,
                    "iam.ca.install",
                    "拒绝导入设备 CA：证书链或密钥校验失败",
                    Map.of("outcome", "REJECTED", "code", exception.code()));
            throw exception;
        }
        String keyEnvelope = secrets.encrypt(command.pkcs8PrivateKeyPem());
        if (keyEnvelope == null || keyEnvelope.isBlank()) {
            throw new BizException(IamErrors.CA_UNAVAILABLE);
        }
        OffsetDateTime timestamp = OffsetDateTime.ofInstant(now, ZoneOffset.UTC);
        List<CaRow> active =
                jdbc.query(
                        "select id, version from sys.iam_ca where status = 'ACTIVE' for update",
                        (rs, rowNum) ->
                                new CaRow(rs.getObject("id", UUID.class), rs.getInt("version")));
        if (active.size() > 1) throw new BizException(IamErrors.CA_UNAVAILABLE);
        UUID caId = active.isEmpty() ? ids.newId() : active.getFirst().id();
        if (active.isEmpty()) {
            jdbc.update(
                    "insert into sys.iam_ca (id, created_at, created_by, updated_at, updated_by, version, name, cert_pem, chain_pem, key_enc, not_after, status) values (?, ?, ?, ?, ?, 0, ?, ?, ?, ?, ?, 'ACTIVE')",
                    caId,
                    timestamp,
                    operator.id(),
                    timestamp,
                    operator.id(),
                    command.name().strip(),
                    command.certificatePem(),
                    command.chainPem(),
                    keyEnvelope,
                    OffsetDateTime.ofInstant(
                            validated.certificate().getNotAfter().toInstant(), ZoneOffset.UTC));
        } else {
            int updated =
                    jdbc.update(
                            "update sys.iam_ca set name = ?, cert_pem = ?, chain_pem = ?, key_enc = ?, not_after = ?, updated_at = ?, updated_by = ?, version = version + 1 where id = ? and status = 'ACTIVE' and version = ?",
                            command.name().strip(),
                            command.certificatePem(),
                            command.chainPem(),
                            keyEnvelope,
                            OffsetDateTime.ofInstant(
                                    validated.certificate().getNotAfter().toInstant(),
                                    ZoneOffset.UTC),
                            timestamp,
                            operator.id(),
                            caId,
                            active.getFirst().version());
            if (updated != 1) throw new BizException(CommonErrors.VERSION_CONFLICT);
        }
        record(
                operator.id(),
                operator.username(),
                caId,
                "iam.ca.install",
                "导入并启用设备中间 CA",
                Map.of(
                        "fingerprint",
                        DeviceCertificateAuthority.fingerprint(validated.certificate())));
        return new CaView(
                caId,
                command.name().strip(),
                DeviceCertificateAuthority.fingerprint(validated.certificate()),
                OffsetDateTime.ofInstant(
                        validated.certificate().getNotAfter().toInstant(), ZoneOffset.UTC));
    }

    @Transactional
    public EnrollmentResponse enroll(EnrollmentRequest command) {
        OffsetDateTime now = OffsetDateTime.now(clock);
        String codeHash = secretsHash(command.enrollCode());
        List<PendingDevice> candidates =
                jdbc.query(
                        "select id, device_no, device_kind, mode, version from sys.iam_device where enroll_code_hmac = ? and enroll_expires_at > ? and status = 'PENDING_ENROLL' for update",
                        (rs, rowNum) ->
                                new PendingDevice(
                                        rs.getObject("id", UUID.class),
                                        rs.getString("device_no"),
                                        rs.getString("device_kind"),
                                        rs.getString("mode"),
                                        rs.getInt("version")),
                        codeHash,
                        now);
        if (candidates.size() != 1) throw new BizException(IamErrors.ENROLLMENT_CODE_INVALID);
        PendingDevice device = candidates.getFirst();
        int validYears = positiveParameter("iam.device.cert-valid-years");
        DeviceCertificateAuthority.IssuedCertificate issued =
                certificateAuthority.issue(
                        loadActiveCa(),
                        command.csrPem(),
                        device.deviceNo(),
                        clock.instant(),
                        validYears);
        X509Certificate leaf = DeviceCertificateAuthority.parseCertificate(issued.certificatePem());
        OffsetDateTime timestamp = OffsetDateTime.now(clock);
        jdbc.update(
                "insert into sys.iam_device_cert (id, created_at, created_by, updated_at, updated_by, version, device_id, serial_no, fingerprint, subject, not_before, not_after, status) values (?, ?, null, ?, null, 0, ?, ?, ?, ?, ?, ?, 'VALID')",
                ids.newId(),
                timestamp,
                timestamp,
                device.id(),
                leaf.getSerialNumber().toString(16),
                issued.fingerprint(),
                leaf.getSubjectX500Principal().getName(),
                OffsetDateTime.ofInstant(leaf.getNotBefore().toInstant(), ZoneOffset.UTC),
                OffsetDateTime.ofInstant(leaf.getNotAfter().toInstant(), ZoneOffset.UTC));
        int updated =
                jdbc.update(
                        "update sys.iam_device set status = 'ACTIVE', enroll_code_hmac = null, enroll_expires_at = null, enrolled_at = ?, model = ?, android_version = ?, nfc_supported = ?, updated_at = ?, version = version + 1 where id = ? and status = 'PENDING_ENROLL' and version = ?",
                        timestamp,
                        command.model(),
                        command.androidVersion(),
                        command.nfcSupported(),
                        timestamp,
                        device.id(),
                        device.version());
        if (updated != 1) throw new BizException(CommonErrors.VERSION_CONFLICT);
        record(
                null,
                device.deviceNo(),
                device.id(),
                "iam.device.enroll",
                "移动终端完成证书注册",
                Map.of("fingerprint", issued.fingerprint()));
        int renewBeforeDays = positiveParameter("iam.device.cert-renew-before-days");
        return new EnrollmentResponse(
                device.deviceNo(),
                device.deviceKind(),
                device.mode(),
                issued.certificatePem(),
                issued.chainPem(),
                issued.fingerprint(),
                OffsetDateTime.ofInstant(issued.notAfter(), ZoneOffset.UTC),
                OffsetDateTime.ofInstant(
                        issued.notAfter().minusSeconds(renewBeforeDays * 86_400L), ZoneOffset.UTC));
    }

    @Transactional
    public EnrollmentResponse renew(RenewalRequest command) {
        TerminalContext terminal = TerminalContextAccess.current();
        OffsetDateTime now = OffsetDateTime.now(clock);
        List<CurrentCertificate> certificates =
                jdbc.query(
                        "select d.id, d.device_no, d.device_kind, d.mode, d.status, d.version as device_version, c.id as cert_id, c.not_after, c.version as cert_version from sys.iam_device d join sys.iam_device_cert c on c.device_id = d.id where d.id = ? and d.status = 'ACTIVE' and c.fingerprint = ? and c.status = 'VALID' and c.not_before <= ? and c.not_after > ? for update of d, c",
                        (rs, rowNum) ->
                                new CurrentCertificate(
                                        rs.getObject("id", UUID.class),
                                        rs.getString("device_no"),
                                        rs.getString("device_kind"),
                                        rs.getString("mode"),
                                        rs.getInt("device_version"),
                                        rs.getObject("cert_id", UUID.class),
                                        rs.getObject("not_after", OffsetDateTime.class),
                                        rs.getInt("cert_version")),
                        terminal.deviceId(),
                        terminal.fingerprint(),
                        now,
                        now);
        if (certificates.size() != 1) throw new BizException(IamErrors.DEVICE_CERT_INVALID);
        CurrentCertificate current = certificates.getFirst();
        int renewBeforeDays = positiveParameter("iam.device.cert-renew-before-days");
        if (current.notAfter().isAfter(now.plusDays(renewBeforeDays))) {
            throw new BizException(IamErrors.DEVICE_STATE_CONFLICT);
        }
        int validYears = positiveParameter("iam.device.cert-valid-years");
        DeviceCertificateAuthority.IssuedCertificate issued =
                certificateAuthority.issue(
                        loadActiveCa(),
                        command.csrPem(),
                        current.deviceNo(),
                        clock.instant(),
                        validYears);
        X509Certificate leaf = DeviceCertificateAuthority.parseCertificate(issued.certificatePem());
        OffsetDateTime timestamp = OffsetDateTime.now(clock);
        jdbc.update(
                "insert into sys.iam_device_cert (id, created_at, created_by, updated_at, updated_by, version, device_id, serial_no, fingerprint, subject, not_before, not_after, status) values (?, ?, null, ?, null, 0, ?, ?, ?, ?, ?, ?, 'VALID')",
                ids.newId(),
                timestamp,
                timestamp,
                current.deviceId(),
                leaf.getSerialNumber().toString(16),
                issued.fingerprint(),
                leaf.getSubjectX500Principal().getName(),
                OffsetDateTime.ofInstant(leaf.getNotBefore().toInstant(), ZoneOffset.UTC),
                OffsetDateTime.ofInstant(leaf.getNotAfter().toInstant(), ZoneOffset.UTC));
        int updated =
                jdbc.update(
                        "update sys.iam_device_cert set status = 'SUPERSEDED', updated_at = ?, version = version + 1 where id = ? and status = 'VALID' and version = ?",
                        timestamp,
                        current.certificateId(),
                        current.certificateVersion());
        if (updated != 1) throw new BizException(CommonErrors.VERSION_CONFLICT);
        int deviceUpdated =
                jdbc.update(
                        "update sys.iam_device set updated_at = ?, version = version + 1 where id = ? and status = 'ACTIVE' and version = ?",
                        timestamp,
                        current.deviceId(),
                        current.deviceVersion());
        if (deviceUpdated != 1) throw new BizException(CommonErrors.VERSION_CONFLICT);
        record(
                null,
                current.deviceNo(),
                current.deviceId(),
                "iam.device.renew",
                "续期移动终端证书",
                Map.of("fingerprint", issued.fingerprint()));
        return new EnrollmentResponse(
                current.deviceNo(),
                current.deviceKind(),
                current.mode(),
                issued.certificatePem(),
                issued.chainPem(),
                issued.fingerprint(),
                OffsetDateTime.ofInstant(issued.notAfter(), ZoneOffset.UTC),
                OffsetDateTime.ofInstant(
                        issued.notAfter().minusSeconds(renewBeforeDays * 86_400L), ZoneOffset.UTC));
    }

    private DeviceCertificateAuthority.ValidatedCa loadActiveCa() {
        List<CaMaterial> materials =
                jdbc.query(
                        "select cert_pem, chain_pem, key_enc from sys.iam_ca where status = 'ACTIVE' for share",
                        (rs, rowNum) ->
                                new CaMaterial(
                                        rs.getString("cert_pem"),
                                        rs.getString("chain_pem"),
                                        rs.getString("key_enc")));
        if (materials.size() != 1) throw new BizException(IamErrors.CA_UNAVAILABLE);
        CaMaterial material = materials.getFirst();
        try {
            String privateKey = secrets.decrypt(material.keyEnvelope());
            return certificateAuthority.validate(
                    material.certificatePem(),
                    material.chainPem(),
                    privateKey,
                    rootFingerprint,
                    clock.instant());
        } catch (BizException exception) {
            throw exception;
        } catch (RuntimeException exception) {
            throw new BizException(IamErrors.CA_UNAVAILABLE);
        }
    }

    private int positiveParameter(String name) {
        int value = parameters.requiredInteger(name);
        if (value < 1) throw new BizException(IamErrors.CA_UNAVAILABLE);
        return value;
    }

    private String secretsHash(String value) {
        if (value == null || value.isBlank())
            throw new BizException(IamErrors.ENROLLMENT_CODE_INVALID);
        try {
            String hash = secretsHashProvider.protect(value).hash();
            if (hash == null || hash.isBlank()) throw new IllegalStateException("缺少注册码摘要");
            return hash;
        } catch (RuntimeException exception) {
            if (exception instanceof BizException businessException) throw businessException;
            throw new BizException(IamErrors.ENROLLMENT_CODE_INVALID);
        }
    }

    private void record(
            UUID operatorId,
            String operatorName,
            UUID targetId,
            String action,
            String summary,
            Map<String, Object> details) {
        audit.log(
                new AuditCommand(
                        "SECURITY",
                        action,
                        "iam",
                        targetId == null ? "IAM_CA" : "IAM_DEVICE",
                        targetId,
                        operatorId,
                        operatorName,
                        summary,
                        details));
    }

    public record ImportActiveCa(
            String name,
            String certificatePem,
            String chainPem,
            String pkcs8PrivateKeyPem,
            String currentPassword) {}

    public record EnrollmentRequest(
            String enrollCode,
            String csrPem,
            String model,
            String androidVersion,
            boolean nfcSupported) {}

    public record RenewalRequest(String csrPem) {}

    public record EnrollmentResponse(
            String deviceNo,
            String deviceKind,
            String mode,
            String certificatePem,
            String certificateChainPem,
            String fingerprint,
            OffsetDateTime notAfter,
            OffsetDateTime renewAt) {}

    public record CaView(UUID id, String name, String fingerprint, OffsetDateTime notAfter) {}

    private record CaRow(UUID id, int version) {}

    private record CaMaterial(String certificatePem, String chainPem, String keyEnvelope) {}

    private record PendingDevice(
            UUID id, String deviceNo, String deviceKind, String mode, int version) {}

    private record CurrentCertificate(
            UUID deviceId,
            String deviceNo,
            String deviceKind,
            String mode,
            int deviceVersion,
            UUID certificateId,
            OffsetDateTime notAfter,
            int certificateVersion) {}
}
