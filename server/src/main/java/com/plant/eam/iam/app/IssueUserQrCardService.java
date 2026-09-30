package com.plant.eam.iam.app;

import com.plant.eam.audit.api.AuditApi;
import com.plant.eam.audit.api.AuditCommand;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.api.SensitiveFieldApi;
import com.plant.eam.iam.api.CurrentUser;
import com.plant.eam.iam.api.CurrentUserApi;
import com.plant.eam.iam.api.UserQueryApi;
import com.plant.eam.iam.api.UserRef;
import com.plant.eam.iam.domain.IamErrors;
import com.plant.eam.iam.spi.QrCardPdfRenderer;
import com.plant.eam.org.api.OrgQueryApi;
import com.plant.eam.org.api.PersonSyncRef;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 按 P1 8.1 签发一次性返回、不可持久化的个人二维码卡片。 */
@Service
public class IssueUserQrCardService {
    private static final SecureRandom RANDOM = new SecureRandom();

    private final JdbcTemplate jdbc;
    private final SensitiveFieldApi sensitiveFields;
    private final UserQueryApi users;
    private final OrgQueryApi organizations;
    private final QrCardPdfRenderer renderer;
    private final CurrentUserApi currentUser;
    private final AuditApi audit;
    private final Clock clock;

    public IssueUserQrCardService(
            JdbcTemplate jdbc,
            SensitiveFieldApi sensitiveFields,
            UserQueryApi users,
            OrgQueryApi organizations,
            QrCardPdfRenderer renderer,
            CurrentUserApi currentUser,
            AuditApi audit,
            Clock clock) {
        this.jdbc = jdbc;
        this.sensitiveFields = sensitiveFields;
        this.users = users;
        this.organizations = organizations;
        this.renderer = renderer;
        this.currentUser = currentUser;
        this.audit = audit;
        this.clock = clock;
    }

    @Transactional(noRollbackFor = BizException.class)
    public byte[] issue(UUID userId, int expectedVersion) {
        CurrentUser operator = currentUser.current();
        Account account = lockAccount(userId);
        if (account == null) {
            reject(operator, userId, CommonErrors.NOT_FOUND.code());
            throw new BizException(CommonErrors.NOT_FOUND);
        }
        if (account.version() != expectedVersion) {
            reject(operator, userId, CommonErrors.VERSION_CONFLICT.code());
            throw new BizException(CommonErrors.VERSION_CONFLICT);
        }
        if (!"ACTIVE".equals(account.status())
                || "SYSTEM".equals(account.userType())
                || users.user(userId).filter(UserRef::active).isEmpty()) {
            reject(operator, userId, CommonErrors.NOT_FOUND.code());
            throw new BizException(CommonErrors.NOT_FOUND);
        }
        PersonSyncRef person =
                organizations
                        .personForSync(account.personId())
                        .filter(candidate -> "ACTIVE".equals(candidate.status()))
                        .orElse(null);
        if (person == null) {
            reject(operator, userId, CommonErrors.NOT_FOUND.code());
            throw new BizException(CommonErrors.NOT_FOUND);
        }

        String payload = QrTokenPayload.generate(RANDOM);
        byte[] pdf;
        try {
            pdf =
                    renderer.render(
                            new QrCardPdfRenderer.QrCard(
                                    payload, person.name(), person.employeeNo()));
        } catch (RuntimeException exception) {
            auditFailure(operator, userId);
            throw new BizException(IamErrors.QR_CARD_RENDERER_UNAVAILABLE);
        }
        if (pdf == null || pdf.length == 0) {
            auditFailure(operator, userId);
            throw new BizException(IamErrors.QR_CARD_RENDERER_UNAVAILABLE);
        }

        OffsetDateTime now = OffsetDateTime.now(clock);
        String hmac = sensitiveFields.protect(payload).hash();
        String offlineHash = sha256(payload);
        int updated =
                jdbc.update(
                        "update sys.iam_user set qr_token_hmac = ?, qr_token_sha = ?, qr_issued_at = ?, updated_at = ?, updated_by = ?, version = version + 1 where id = ? and version = ?",
                        hmac,
                        offlineHash,
                        now,
                        now,
                        operator.id(),
                        userId,
                        expectedVersion);
        if (updated != 1) {
            reject(operator, userId, CommonErrors.VERSION_CONFLICT.code());
            throw new BizException(CommonErrors.VERSION_CONFLICT);
        }
        audit.log(
                new AuditCommand(
                        "SECURITY",
                        "iam.user.qr.issue",
                        "iam",
                        "IAM_USER",
                        userId,
                        operator.id(),
                        operator.username(),
                        "管理员签发个人二维码卡片",
                        Map.of("outcome", "SUCCESS", "version", expectedVersion)));
        return pdf;
    }

    private Account lockAccount(UUID userId) {
        return jdbc
                .query(
                        "select person_id, user_type, status, version from sys.iam_user where id = ? for update",
                        (rs, rowNum) ->
                                new Account(
                                        rs.getObject("person_id", UUID.class),
                                        rs.getString("user_type"),
                                        rs.getString("status"),
                                        rs.getInt("version")),
                        userId)
                .stream()
                .findFirst()
                .orElse(null);
    }

    private void reject(CurrentUser operator, UUID userId, String code) {
        audit.log(
                new AuditCommand(
                        "SECURITY",
                        "iam.user.qr.issue",
                        "iam",
                        "IAM_USER",
                        userId,
                        operator.id(),
                        operator.username(),
                        "拒绝签发个人二维码卡片",
                        Map.of("outcome", "REJECTED", "code", code)));
    }

    private void auditFailure(CurrentUser operator, UUID userId) {
        audit.log(
                new AuditCommand(
                        "SECURITY",
                        "iam.user.qr.issue",
                        "iam",
                        "IAM_USER",
                        userId,
                        operator.id(),
                        operator.username(),
                        "个人二维码卡片渲染失败",
                        Map.of(
                                "outcome",
                                "FAILED",
                                "code",
                                IamErrors.QR_CARD_RENDERER_UNAVAILABLE.code())));
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of()
                    .formatHex(
                            MessageDigest.getInstance("SHA-256")
                                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 算法不可用", exception);
        }
    }

    private record Account(UUID personId, String userType, String status, int version) {}
}
