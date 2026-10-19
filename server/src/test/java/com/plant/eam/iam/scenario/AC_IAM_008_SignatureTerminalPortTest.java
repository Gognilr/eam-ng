package com.plant.eam.iam.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.plant.eam.audit.spi.SignatureTerminalPort;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.api.SensitiveFieldApi;
import com.plant.eam.common.security.UserPrincipal;
import com.plant.eam.config.api.ParamApi;
import com.plant.eam.iam.domain.IamErrors;
import com.plant.eam.iam.security.TerminalContext;
import com.plant.eam.support.DemoIntegrationTest;
import com.plant.eam.support.PostgresTestSupport;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.password.PasswordEncoder;

@DemoIntegrationTest
@DisplayName("AC-IAM-008 IAM 通过审计自有 SPI 复核可信终端签名身份")
class AC_IAM_008_SignatureTerminalPortTest extends PostgresTestSupport {

    private static final String PIN = "123456";
    private static final String AUDIT_ACTION = "iam.signature-terminal.reauth";

    @Autowired private ObjectProvider<SignatureTerminalPort> terminalPortProvider;

    @Autowired private JdbcTemplate jdbc;

    @Autowired private PasswordEncoder passwordEncoder;

    @Autowired private SensitiveFieldApi sensitiveFields;

    @Autowired private Clock clock;

    @Autowired private ParamApi parameters;

    @AfterEach
    void clearAuthentication() {
        SecurityContextHolder.clearContext();
    }

    @Test
    @DisplayName("个人 PIN 与共用终端二维码/卡加 PIN 均只返回当前可信终端编号且不签发令牌")
    void verifiesCurrentUserForPersonalAndSharedMethodsWithoutIssuingTokens() {
        SignatureTerminalPort provider = terminalPort();

        Fixture personal = fixture("PERSONAL", null, null);
        authenticate(personal);
        assertThat(provider.verifyCurrentUser("PIN", PIN, personal.userId()))
                .isEqualTo(personal.deviceId());
        assertNoTokens(personal.deviceId());
        assertPinState(personal.userId(), 0, null);

        Fixture shared = fixture("SHARED", null, null);
        authenticate(shared);
        jdbc.update("update sys.iam_user set pin_failed_count = 2 where id = ?", shared.userId());
        assertThat(
                        provider.verifyCurrentUser(
                                "QR_PIN", jsonCredential(shared.qrPayload(), PIN), shared.userId()))
                .isEqualTo(shared.deviceId());
        assertPinState(shared.userId(), 0, null);
        assertNoTokens(shared.deviceId());

        assertThat(
                        provider.verifyCurrentUser(
                                "CARD_PIN",
                                jsonCredential(" " + shared.cardUid().toLowerCase() + " ", PIN),
                                shared.userId()))
                .isEqualTo(shared.deviceId());
        assertNoTokens(shared.deviceId());
    }

    @Test
    @DisplayName("拒绝请求自报用户、他人二维码、错终端模式和非规范双因子 JSON")
    void rejectsForgedIdentityCredentialAndMethodScope() {
        Fixture shared = fixture("SHARED", null, null);
        String otherQr = "EAM1:USR:abcdef0123456789abcdef0123456789";
        UUID otherUser = insertAccount(shared.orgId(), otherQr, "OTHER");
        authenticate(shared);

        reject("PIN", PIN, otherUser);
        reject("QR_PIN", jsonCredential(otherQr, PIN), shared.userId());
        assertPinState(otherUser, 0, null);
        reject(
                "QR_PIN",
                "{\"credential\":\""
                        + shared.qrPayload()
                        + "\",\"credential\":\""
                        + shared.qrPayload()
                        + "\",\"pin\":\""
                        + PIN
                        + "\"}",
                shared.userId());
        reject(
                "CARD_PIN",
                "{\"credential\":\""
                        + shared.cardUid()
                        + "\",\"pin\":\""
                        + PIN
                        + "\",\"extra\":\"x\"}",
                shared.userId());
        reject("QR_PIN", shared.qrPayload(), shared.userId());
        assertNoTokens(shared.deviceId());
        assertAuditContainsNoCredentials(
                shared.userId(), PIN, otherQr, shared.qrPayload(), shared.cardUid());

        Fixture personal = fixture("PERSONAL", null, null);
        authenticate(personal);
        reject("CARD_PIN", jsonCredential(personal.cardUid(), PIN), personal.userId());
        assertNoTokens(personal.deviceId());
    }

    @Test
    @DisplayName("缺少可信终端上下文或当前认证用户时拒绝并仅写脱敏安全审计")
    void rejectsMissingTerminalOrAuthenticatedPrincipal() {
        Fixture fixture = fixture("PERSONAL", null, null);
        authenticate(fixture);
        ((AbstractAuthenticationToken) SecurityContextHolder.getContext().getAuthentication())
                .setDetails(null);
        reject("PIN", PIN, fixture.userId());
        assertAuditContainsNoCredentials(
                fixture.userId(), PIN, fixture.qrPayload(), fixture.cardUid());

        SecurityContextHolder.clearContext();
        reject("PIN", PIN, fixture.userId());
        List<String> anonymousAttempt =
                jdbc.query(
                        "select detail::text from sys.aud_log where action = ? and operator_id is null",
                        (rs, rowNum) -> rs.getString(1),
                        AUDIT_ACTION);
        assertThat(anonymousAttempt).isNotEmpty();
        for (String detail : anonymousAttempt) {
            assertThat(detail).contains("\"method\"", "\"result\"", "IAM-013");
            assertThat(detail).doesNotContain(PIN, fixture.qrPayload(), fixture.cardUid());
        }
        List<String> anonymousDetailKeys =
                jdbc.query(
                        "select jsonb_object_keys(detail) from sys.aud_log where action = ? and operator_id is null",
                        (rs, rowNum) -> rs.getString(1),
                        AUDIT_ACTION);
        assertThat(anonymousDetailKeys).containsOnly("method", "result", "code");
        assertNoTokens(fixture.deviceId());
    }

    @Test
    @DisplayName("PIN 错误按配置累计并锁定；审计不包含 PIN 或介质凭据")
    void pinFailuresUseConfiguredLockoutAndSafeAuditDetails() {
        Fixture personal = fixture("PERSONAL", null, null);
        authenticate(personal);
        String wrongPin = "654321";

        int maximumFailures = parameters.requiredInteger("iam.pin.max-fails");
        for (int i = 0; i < maximumFailures; i++) reject("PIN", wrongPin, personal.userId());

        OffsetDateTime lockedUntil =
                jdbc.queryForObject(
                        "select pin_locked_until from sys.iam_user where id = ?",
                        OffsetDateTime.class,
                        personal.userId());
        assertPinState(personal.userId(), maximumFailures, lockedUntil);
        assertThat(lockedUntil).isAfter(OffsetDateTime.now(clock));
        reject("PIN", PIN, personal.userId());
        assertPinState(personal.userId(), maximumFailures, lockedUntil);
        assertAuditContainsNoCredentials(
                personal.userId(),
                PIN,
                wrongPin,
                personal.qrPayload(),
                personal.cardUid(),
                personal.fingerprint());
        assertNoTokens(personal.deviceId());
    }

    @Test
    @DisplayName("停用账号/人员、终端范围外用户和无效证书均拒绝")
    void rejectsInactiveOrOutOfScopeIdentityAndTerminal() {
        Fixture disabledAccount = fixture("PERSONAL", null, null);
        jdbc.update(
                "update sys.iam_user set status = 'DISABLED' where id = ?",
                disabledAccount.userId());
        authenticate(disabledAccount);
        reject("PIN", PIN, disabledAccount.userId());

        Fixture inactivePerson = fixture("PERSONAL", null, null);
        jdbc.update(
                "update sys.org_person set status = 'LEFT', left_date = current_date where id = ?",
                inactivePerson.personId());
        authenticate(inactivePerson);
        reject("PIN", PIN, inactivePerson.userId());

        UUID terminalOrg = unit();
        UUID outsideOrg = unit();
        Fixture outside = fixture("SHARED", terminalOrg, outsideOrg);
        authenticate(outside);
        reject("CARD_PIN", jsonCredential(outside.cardUid(), PIN), outside.userId());

        Fixture invalidCert = fixture("PERSONAL", null, null);
        jdbc.update(
                "update sys.iam_device_cert set status = 'REVOKED', revoked_at = ? where device_id = ?",
                OffsetDateTime.now(clock),
                invalidCert.deviceId());
        authenticate(invalidCert);
        reject("PIN", PIN, invalidCert.userId());

        assertAuditContainsNoCredentials(
                disabledAccount.userId(),
                PIN,
                disabledAccount.qrPayload(),
                disabledAccount.cardUid());
        assertAuditContainsNoCredentials(
                inactivePerson.userId(), PIN, inactivePerson.qrPayload(), inactivePerson.cardUid());
        assertAuditContainsNoCredentials(
                outside.userId(), PIN, outside.qrPayload(), outside.cardUid());
        assertAuditContainsNoCredentials(
                invalidCert.userId(), PIN, invalidCert.qrPayload(), invalidCert.cardUid());
    }

    private Fixture fixture(String mode, UUID ownerOrgId, UUID personOrgId) {
        UUID orgId = personOrgId == null ? unit() : personOrgId;
        String qrPayload =
                "EAM1:USR:" + UUID.randomUUID().toString().replace("-", "").toLowerCase();
        String cardUid =
                UUID.randomUUID().toString().replace("-", "").substring(0, 8).toUpperCase();
        UUID personId = insertPerson(orgId);
        UUID userId = insertAccount(orgId, qrPayload, cardUid, personId);
        UUID deviceId = UUID.randomUUID();
        String deviceNo = "TERM-" + deviceId.toString().substring(0, 8);
        UUID terminalOwnerOrgId =
                "SHARED".equals(mode) ? ownerOrgId == null ? orgId : ownerOrgId : null;
        UUID terminalOwnerUserId = "PERSONAL".equals(mode) ? userId : null;
        String fingerprint =
                (UUID.randomUUID().toString() + UUID.randomUUID().toString())
                        .replace("-", "")
                        .toLowerCase();
        jdbc.update(
                "insert into sys.iam_device (id, device_no, name, device_kind, mode, owner_org_id, owner_user_id, status) values (?, ?, ?, 'EX_PAD', ?, ?, ?, 'ACTIVE')",
                deviceId,
                deviceNo,
                deviceNo,
                mode,
                terminalOwnerOrgId,
                terminalOwnerUserId);
        OffsetDateTime now = OffsetDateTime.now(clock);
        jdbc.update(
                "insert into sys.iam_device_cert (device_id, serial_no, fingerprint, subject, not_before, not_after, status) values (?, ?, ?, ?, ?, ?, 'VALID')",
                deviceId,
                "serial-" + deviceId,
                fingerprint,
                "CN=" + deviceNo,
                now.minusDays(1),
                now.plusDays(1));
        TerminalContext terminal =
                new TerminalContext(
                        deviceId,
                        deviceNo,
                        "EX_PAD",
                        mode,
                        terminalOwnerOrgId,
                        terminalOwnerUserId,
                        "ACTIVE",
                        fingerprint);
        return new Fixture(
                userId, personId, orgId, deviceId, fingerprint, terminal, qrPayload, cardUid);
    }

    private UUID insertAccount(UUID orgId, String qrPayload, String cardUid) {
        return insertAccount(orgId, qrPayload, cardUid, insertPerson(orgId));
    }

    private UUID insertAccount(UUID orgId, String qrPayload, String cardUid, UUID personId) {
        UUID userId = UUID.randomUUID();
        OffsetDateTime now = OffsetDateTime.now(clock);
        jdbc.update(
                "insert into sys.iam_user (id, created_at, updated_at, version, username, person_id, user_type, status, password_hash, password_changed_at, must_change_password, failed_count, pin_hash, pin_failed_count, qr_token_hmac, card_uid_hmac) values (?, ?, ?, 0, ?, ?, 'INTERNAL', 'ACTIVE', ?, ?, false, 0, ?, 0, ?, ?)",
                userId,
                now,
                now,
                "user-" + userId.toString().substring(0, 8),
                personId,
                passwordEncoder.encode("password-placeholder"),
                now,
                passwordEncoder.encode(PIN),
                sensitiveFields.protect(qrPayload).hash(),
                sensitiveFields.protect(cardUid.strip().toUpperCase(java.util.Locale.ROOT)).hash());
        return userId;
    }

    private UUID insertPerson(UUID orgId) {
        UUID personId = UUID.randomUUID();
        String employeeNo = "E" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        jdbc.update(
                "insert into sys.org_person (id, emp_no, name, person_type, org_unit_id, status) values (?, ?, ?, 'EMPLOYEE', ?, 'ACTIVE')",
                personId,
                employeeNo,
                employeeNo,
                orgId);
        return personId;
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

    private void authenticate(Fixture fixture) {
        UserPrincipal principal =
                new UserPrincipal(
                        fixture.userId(),
                        fixture.personId(),
                        fixture.orgId(),
                        "user-" + fixture.userId().toString().substring(0, 8),
                        false,
                        1,
                        List.of(),
                        fixture.deviceId(),
                        "QR_PIN",
                        "EX_PAD",
                        fixture.terminal().mode());
        var authentication =
                UsernamePasswordAuthenticationToken.authenticated(
                        principal, null, principal.getAuthorities());
        authentication.setDetails(fixture.terminal());
        var context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(authentication);
        SecurityContextHolder.setContext(context);
    }

    private void reject(String method, String credential, UUID userId) {
        assertThatThrownBy(() -> terminalPort().verifyCurrentUser(method, credential, userId))
                .isInstanceOf(BizException.class)
                .extracting(exception -> ((BizException) exception).code())
                .isEqualTo(IamErrors.QUICK_LOGIN_REJECTED.code());
    }

    private SignatureTerminalPort terminalPort() {
        List<SignatureTerminalPort> ports = terminalPortProvider.orderedStream().toList();
        assertThat(ports).hasSize(1);
        return ports.getFirst();
    }

    private void assertNoTokens(UUID deviceId) {
        assertThat(
                        jdbc.queryForObject(
                                "select count(*) from sys.iam_app_token where device_id = ?",
                                Integer.class,
                                deviceId))
                .isZero();
    }

    private void assertPinState(UUID userId, int failures, OffsetDateTime lockedUntil) {
        PinState state =
                jdbc.queryForObject(
                        "select pin_failed_count, pin_locked_until from sys.iam_user where id = ?",
                        (rs, row) ->
                                new PinState(
                                        rs.getInt("pin_failed_count"),
                                        rs.getObject("pin_locked_until", OffsetDateTime.class)),
                        userId);
        assertThat(state.failures()).isEqualTo(failures);
        assertThat(state.lockedUntil()).isEqualTo(lockedUntil);
    }

    private void assertAuditContainsNoCredentials(UUID operatorId, String... secrets) {
        List<String> entries =
                jdbc.query(
                        "select summary || ':' || coalesce(detail::text, '') from sys.aud_log where action = ? and operator_id = ?",
                        (rs, rowNum) -> rs.getString(1),
                        AUDIT_ACTION,
                        operatorId);
        assertThat(entries).isNotEmpty();
        for (String entry : entries) {
            assertThat(entry).contains("\"method\"", "\"result\"", "IAM-013");
            for (String secret : secrets) assertThat(entry).doesNotContain(secret);
        }
        List<String> detailKeys =
                jdbc.query(
                        "select jsonb_object_keys(detail) from sys.aud_log where action = ? and operator_id = ?",
                        (rs, rowNum) -> rs.getString(1),
                        AUDIT_ACTION,
                        operatorId);
        assertThat(detailKeys).containsOnly("method", "result", "code");
    }

    private static String jsonCredential(String credential, String pin) {
        return "{\"credential\":\"" + credential + "\",\"pin\":\"" + pin + "\"}";
    }

    private record Fixture(
            UUID userId,
            UUID personId,
            UUID orgId,
            UUID deviceId,
            String fingerprint,
            TerminalContext terminal,
            String qrPayload,
            String cardUid) {}

    private record PinState(int failures, OffsetDateTime lockedUntil) {}
}
