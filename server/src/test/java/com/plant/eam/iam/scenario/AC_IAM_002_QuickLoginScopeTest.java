package com.plant.eam.iam.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.plant.eam.common.api.BizException;
import com.plant.eam.common.api.SensitiveFieldApi;
import com.plant.eam.iam.app.MobileAuthenticationService;
import com.plant.eam.iam.app.MobileAuthenticationService.TokenPair;
import com.plant.eam.iam.domain.IamErrors;
import com.plant.eam.iam.security.TerminalContext;
import com.plant.eam.support.DemoIntegrationTest;
import com.plant.eam.support.PostgresTestSupport;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;

@DemoIntegrationTest
@DisplayName("AC-IAM-002 共用终端快速登录受服务端组织范围约束")
class AC_IAM_002_QuickLoginScopeTest extends PostgresTestSupport {

    @Autowired private JdbcTemplate jdbc;

    @Autowired private MobileAuthenticationService mobileAuthentication;

    @Autowired private PasswordEncoder passwordEncoder;

    @Autowired private SensitiveFieldApi sensitiveFields;

    @Autowired private Clock clock;

    @Test
    @DisplayName("范围内已绑定 IC 卡加 PIN 后由服务器签发与终端绑定的令牌")
    void cardPinLoginSucceedsForPersonWithinSharedTerminalOrg() {
        UUID orgId = unit();
        UUID userId = account(orgId, "04a1");
        TerminalContext terminal = sharedTerminal(orgId);

        TokenPair tokens =
                mobileAuthentication.quickLogin(
                        terminal, "CARD", "04a1", "123456", "192.0.2.1", "test-agent");

        assertThat(tokens.loginType()).isEqualTo("CARD_PIN");
        assertThat(tokens.userId()).isEqualTo(userId);
        assertThat(
                        jdbc.queryForObject(
                                "select count(*) from sys.iam_app_token where user_id = ? and device_id = ? and revoked_at is null",
                                Integer.class,
                                userId,
                                terminal.deviceId()))
                .isEqualTo(2);
    }

    @Test
    @DisplayName("不能用共享终端之外人员的卡 UID 和 PIN 登录")
    void rejectsCardPinLoginForPersonOutsideSharedTerminalOrg() {
        UUID terminalOrgId = unit();
        UUID otherOrgId = unit();
        account(otherOrgId, "09ff");
        TerminalContext terminal = sharedTerminal(terminalOrgId);

        assertThatThrownBy(
                        () ->
                                mobileAuthentication.quickLogin(
                                        terminal,
                                        "CARD",
                                        "09ff",
                                        "123456",
                                        "192.0.2.2",
                                        "test-agent"))
                .isInstanceOf(BizException.class)
                .extracting(exception -> ((BizException) exception).code())
                .isEqualTo(IamErrors.QUICK_LOGIN_REJECTED.code());
        assertThat(
                        jdbc.queryForObject(
                                "select count(*) from sys.iam_app_token where device_id = ?",
                                Integer.class,
                                terminal.deviceId()))
                .isZero();
    }

    @Test
    @DisplayName("二维码快速登录只接受完整规范载荷并按完整 UTF-8 载荷校验 HMAC")
    void qrLoginRequiresFullCanonicalPayload() {
        UUID orgId = unit();
        String suffix = "0a1b2c3d4e5f67890123456789abcdef";
        String payload = "EAM1:USR:" + suffix;
        UUID validUser = account(orgId, "VALID-QR-CARD");
        jdbc.update(
                "update sys.iam_user set qr_token_hmac = ? where id = ?",
                sensitiveFields.protect(payload).hash(),
                validUser);

        TokenPair tokens =
                mobileAuthentication.quickLogin(
                        sharedTerminal(orgId), "QR", payload, "123456", "192.0.2.3", "test-agent");

        assertThat(tokens.userId()).isEqualTo(validUser);
        assertThat(tokens.loginType()).isEqualTo("QR_PIN");

        UUID suffixOnlyUser = account(orgId, "SUFFIX-QR-CARD");
        jdbc.update(
                "update sys.iam_user set qr_token_hmac = ? where id = ?",
                sensitiveFields.protect(suffix).hash(),
                suffixOnlyUser);
        TerminalContext suffixTerminal = sharedTerminal(orgId);
        assertThatThrownBy(
                        () ->
                                mobileAuthentication.quickLogin(
                                        suffixTerminal,
                                        "QR",
                                        suffix,
                                        "123456",
                                        "192.0.2.4",
                                        "test-agent"))
                .isInstanceOf(BizException.class)
                .extracting(exception -> ((BizException) exception).code())
                .isEqualTo(IamErrors.QUICK_LOGIN_REJECTED.code());
        assertThat(
                        jdbc.queryForObject(
                                "select count(*) from sys.iam_app_token where device_id = ?",
                                Integer.class,
                                suffixTerminal.deviceId()))
                .isZero();

        UUID nonCanonicalUser = account(orgId, "UPPER-QR-CARD");
        String nonCanonical = "EAM1:USR:0A1b2c3d4e5f67890123456789abcdef";
        jdbc.update(
                "update sys.iam_user set qr_token_hmac = ? where id = ?",
                sensitiveFields.protect(nonCanonical).hash(),
                nonCanonicalUser);
        TerminalContext nonCanonicalTerminal = sharedTerminal(orgId);
        assertThatThrownBy(
                        () ->
                                mobileAuthentication.quickLogin(
                                        nonCanonicalTerminal,
                                        "QR",
                                        nonCanonical,
                                        "123456",
                                        "192.0.2.5",
                                        "test-agent"))
                .isInstanceOf(BizException.class)
                .extracting(exception -> ((BizException) exception).code())
                .isEqualTo(IamErrors.QUICK_LOGIN_REJECTED.code());
        assertThat(
                        jdbc.queryForObject(
                                "select count(*) from sys.iam_app_token where device_id = ?",
                                Integer.class,
                                nonCanonicalTerminal.deviceId()))
                .isZero();
    }

    private UUID unit() {
        String typeCode = "T" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        jdbc.update(
                "insert into sys.org_type (id, code, name) values (?, ?, ?)",
                UUID.randomUUID(),
                typeCode,
                typeCode);
        UUID id = UUID.randomUUID();
        String code = "U" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        jdbc.update(
                "insert into sys.org_unit (id, path, depth, code, name, type_code, status) values (?, ?, 1, ?, ?, ?, 'ACTIVE')",
                id,
                "/" + id + "/",
                code,
                code,
                typeCode);
        return id;
    }

    private UUID account(UUID orgId, String rawCardUid) {
        UUID personId = UUID.randomUUID();
        String employeeNo = "E" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        jdbc.update(
                "insert into sys.org_person (id, emp_no, name, person_type, org_unit_id, status) values (?, ?, ?, 'EMPLOYEE', ?, 'ACTIVE')",
                personId,
                employeeNo,
                employeeNo,
                orgId);
        UUID userId = UUID.randomUUID();
        OffsetDateTime now = OffsetDateTime.now(clock);
        String cardHash =
                sensitiveFields.protect(rawCardUid.toUpperCase(java.util.Locale.ROOT)).hash();
        jdbc.update(
                "insert into sys.iam_user (id, created_at, updated_at, version, username, person_id, user_type, status, password_hash, password_changed_at, must_change_password, failed_count, pin_hash, card_uid_hmac) values (?, ?, ?, 0, ?, ?, 'INTERNAL', 'ACTIVE', ?, ?, false, 0, ?, ?)",
                userId,
                now,
                now,
                "user-" + employeeNo,
                personId,
                passwordEncoder.encode("password-placeholder"),
                now,
                passwordEncoder.encode("123456"),
                cardHash);
        return userId;
    }

    private TerminalContext sharedTerminal(UUID ownerOrgId) {
        UUID deviceId = UUID.randomUUID();
        String deviceNo = "TERM-" + UUID.randomUUID().toString().substring(0, 8);
        jdbc.update(
                "insert into sys.iam_device (id, device_no, name, device_kind, mode, owner_org_id, status) values (?, ?, ?, 'EX_PAD', 'SHARED', ?, 'ACTIVE')",
                deviceId,
                deviceNo,
                deviceNo,
                ownerOrgId);
        return new TerminalContext(
                deviceId, deviceNo, "EX_PAD", "SHARED", ownerOrgId, null, "ACTIVE", "f".repeat(64));
    }
}
