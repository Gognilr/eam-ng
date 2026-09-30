package com.plant.eam.iam.app;

import com.plant.eam.audit.api.AuditApi;
import com.plant.eam.audit.api.AuditCommand;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.config.api.ParamApi;
import com.plant.eam.iam.api.CredentialVerificationApi;
import com.plant.eam.iam.api.CurrentUser;
import com.plant.eam.iam.api.CurrentUserApi;
import com.plant.eam.iam.domain.IamErrors;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Maintains quick-login credentials for the authenticated account only. */
@Service
public class MobileCredentialService {

    private final JdbcTemplate jdbc;
    private final PasswordEncoder passwordEncoder;
    private final CredentialVerificationApi credentialVerification;
    private final CurrentUserApi currentUser;
    private final ParamApi parameters;
    private final AuditApi audit;
    private final Clock clock;

    public MobileCredentialService(
            JdbcTemplate jdbc,
            PasswordEncoder passwordEncoder,
            CredentialVerificationApi credentialVerification,
            CurrentUserApi currentUser,
            ParamApi parameters,
            AuditApi audit,
            Clock clock) {
        this.jdbc = jdbc;
        this.passwordEncoder = passwordEncoder;
        this.credentialVerification = credentialVerification;
        this.currentUser = currentUser;
        this.parameters = parameters;
        this.audit = audit;
        this.clock = clock;
    }

    @Transactional(noRollbackFor = BizException.class)
    public void setCurrentPin(String currentPassword, String pin) {
        CurrentUser operator = currentUser.current();
        if (!credentialVerification.verifyCurrentPassword(currentPassword)) {
            record(
                    operator,
                    "拒绝设置 PIN：当前口令复核失败",
                    "REJECTED",
                    IamErrors.CURRENT_PASSWORD_INVALID.code());
            throw new BizException(IamErrors.CURRENT_PASSWORD_INVALID);
        }

        int expectedLength = parameters.requiredInteger("iam.pin.length");
        if (expectedLength < 1
                || pin == null
                || pin.length() != expectedLength
                || !pin.matches("[0-9]+")) {
            record(operator, "拒绝设置 PIN：格式无效", "REJECTED", CommonErrors.VALIDATION_FAILED.code());
            throw new BizException(CommonErrors.VALIDATION_FAILED);
        }

        AccountState account =
                jdbc
                        .query(
                                "select status, user_type from sys.iam_user where id = ? for update",
                                (rs, rowNum) ->
                                        new AccountState(
                                                rs.getString("status"), rs.getString("user_type")),
                                operator.id())
                        .stream()
                        .findFirst()
                        .orElse(null);
        if (account == null
                || !"ACTIVE".equals(account.status())
                || "SYSTEM".equals(account.userType())) {
            record(operator, "拒绝设置 PIN：账号状态不允许", "REJECTED", CommonErrors.ACCESS_DENIED.code());
            throw new BizException(CommonErrors.ACCESS_DENIED);
        }

        OffsetDateTime now = OffsetDateTime.now(clock);
        jdbc.update(
                "update sys.iam_user set pin_hash = ?, pin_failed_count = 0, pin_locked_until = null, updated_at = ?, updated_by = ?, version = version + 1 where id = ?",
                passwordEncoder.encode(pin),
                now,
                operator.id(),
                operator.id());
        record(operator, "设置快速登录 PIN", "SUCCESS", null);
    }

    private void record(CurrentUser operator, String summary, String outcome, String code) {
        Map<String, Object> details =
                code == null
                        ? Map.of("outcome", outcome)
                        : Map.of("outcome", outcome, "code", code);
        audit.log(
                new AuditCommand(
                        "SECURITY",
                        "iam.user.pin.set",
                        "iam",
                        "IAM_USER",
                        operator.id(),
                        operator.id(),
                        operator.username(),
                        summary,
                        details));
    }

    private record AccountState(String status, String userType) {}
}
