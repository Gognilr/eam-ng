package com.plant.eam.iam.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.plant.eam.common.api.BizException;
import com.plant.eam.common.api.SecretEnvelopeApi;
import com.plant.eam.common.security.UserPrincipal;
import com.plant.eam.iam.app.TerminalAdministrationService;
import com.plant.eam.iam.app.TerminalAdministrationService.DeviceView;
import com.plant.eam.iam.app.TerminalAdministrationService.IssueEnrollmentCode;
import com.plant.eam.iam.app.TerminalAdministrationService.RegisterDevice;
import com.plant.eam.iam.app.TerminalAdministrationService.VersionCommand;
import com.plant.eam.iam.app.TerminalCertificateService;
import com.plant.eam.iam.app.TerminalCertificateService.EnrollmentRequest;
import com.plant.eam.iam.app.TerminalCertificateService.EnrollmentResponse;
import com.plant.eam.iam.app.TerminalCertificateService.ImportActiveCa;
import com.plant.eam.iam.domain.IamErrors;
import com.plant.eam.iam.security.TerminalContext;
import com.plant.eam.iam.support.TerminalCertificateFixtures;
import com.plant.eam.iam.support.TerminalCertificateFixtures.Authority;
import com.plant.eam.iam.web.MobileAuthController;
import com.plant.eam.iam.web.MobileDeviceController;
import com.plant.eam.support.DemoIntegrationTest;
import com.plant.eam.support.PostgresTestSupport;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.ObjectMapper;

@DemoIntegrationTest
@TestPropertySource(
        properties = {
            "eam.security.trusted-proxies=127.0.0.1",
            "eam.security.enrollment-proxies=127.0.0.1"
        })
@DisplayName("AC-IAM-005 终端停用、待清除和清除确认")
class AC_IAM_005_DeviceDisableWipeTest extends PostgresTestSupport {

    private static final Authority TEST_CA = TerminalCertificateFixtures.newAuthority(90);
    private static final String ADMIN_PASSWORD = "current-secret";

    @Autowired private JdbcTemplate jdbc;

    @Autowired private TerminalAdministrationService terminals;

    @Autowired private TerminalCertificateService certificates;

    @Autowired private PasswordEncoder passwordEncoder;

    @Autowired private SecretEnvelopeApi secretEnvelopes;

    @Autowired private Clock clock;

    @Autowired private MockMvc mockMvc;

    @Autowired private ObjectMapper objectMapper;

    @DynamicPropertySource
    static void certificateProperties(DynamicPropertyRegistry registry) {
        registry.add("eam.security.iam-root-ca-sha256", TEST_CA::rootFingerprint);
        registry.add("eam.security.enrollment-base-url", () -> "https://eam.test.invalid/mobile");
    }

    @AfterEach
    void clearAuthentication() {
        SecurityContextHolder.clearContext();
    }

    @Test
    @DisplayName("复核口令后加密保存 CA，注册码一次性签发设备证书并可在有效期内续期")
    void importsCaEnrollsOnceAndRenewsCertificate() throws Exception {
        AdminAccount admin = createAdmin();
        authenticate(admin);

        certificates.installActiveCa(
                new ImportActiveCa(
                        "WP-1.15 ephemeral CA",
                        TEST_CA.intermediateCertificatePem(),
                        TEST_CA.rootCertificatePem(),
                        TEST_CA.intermediatePrivateKeyPem(),
                        ADMIN_PASSWORD));

        String encryptedKey =
                jdbc.queryForObject(
                        "select key_enc from sys.iam_ca where status = 'ACTIVE'", String.class);
        assertThat(encryptedKey).doesNotContain("BEGIN PRIVATE KEY");
        assertThat(secretEnvelopes.decrypt(encryptedKey))
                .isEqualTo(TEST_CA.intermediatePrivateKeyPem());

        DeviceView device =
                terminals.register(
                        new RegisterDevice(
                                "TERM-LIFECYCLE-1",
                                "WP-1.15 test tablet",
                                "EX_PAD",
                                "SHARED",
                                admin.orgId(),
                                null,
                                "test-model",
                                "15",
                                true,
                                "ephemeral integration fixture"));
        var enrollmentCode =
                terminals.issueEnrollmentCode(
                        device.id(), new IssueEnrollmentCode(device.version()));
        assertThat(enrollmentCode.payload())
                .startsWith("EAM1:ENROLL:https://eam.test.invalid/mobile:");
        String rawCode =
                enrollmentCode.payload().substring(enrollmentCode.payload().lastIndexOf(':') + 1);

        var issued = enrollThroughApi(rawCode);

        assertThat(issued.deviceNo()).isEqualTo(device.deviceNo());
        assertThat(issued.deviceKind()).isEqualTo(device.deviceKind());
        assertThat(issued.mode()).isEqualTo(device.mode());
        assertThat(issued.renewAt()).isEqualTo(issued.notAfter().minusDays(30));
        assertThat(
                        TerminalCertificateFixtures.certificate(issued.certificatePem())
                                .getSubjectX500Principal()
                                .getName())
                .contains(device.deviceNo());
        assertThat(
                        jdbc.queryForObject(
                                "select status from sys.iam_device where id = ?",
                                String.class,
                                device.id()))
                .isEqualTo("ACTIVE");
        assertThat(
                        jdbc.queryForObject(
                                "select count(*) from sys.iam_device_cert where device_id = ? and status = 'VALID'",
                                Integer.class,
                                device.id()))
                .isEqualTo(1);
        assertThat(
                        jdbc.queryForObject(
                                "select enroll_code_hmac from sys.iam_device where id = ?",
                                String.class,
                                device.id()))
                .isNull();
        assertThatThrownBy(
                        () ->
                                certificates.enroll(
                                        new EnrollmentRequest(
                                                rawCode,
                                                TerminalCertificateFixtures.csr(
                                                        TerminalCertificateFixtures.keyPair()),
                                                "test-model",
                                                "15",
                                                true)))
                .isInstanceOf(BizException.class)
                .extracting(exception -> ((BizException) exception).code())
                .isEqualTo(IamErrors.ENROLLMENT_CODE_INVALID.code());

        var trustResult =
                mockMvc.perform(
                                post("/mapi/v1/iam/devices/renew")
                                        .with(
                                                request -> {
                                                    request.setRemoteAddr("127.0.0.1");
                                                    return request;
                                                })
                                        .header("X-Client-Cert-Fingerprint", issued.fingerprint())
                                        .contentType(MediaType.APPLICATION_JSON)
                                        .content(
                                                "{\"csrPem\":\""
                                                        + TerminalCertificateFixtures.csr(
                                                                        TerminalCertificateFixtures
                                                                                .keyPair())
                                                                .replace("\r\n", "\\n")
                                                                .replace("\n", "\\n")
                                                        + "\"}"))
                        .andReturn();
        assertThat(trustResult.getResponse().getStatus())
                .as("持登记证书的受信代理请求应进入续期策略校验")
                .isEqualTo(409);
        assertThat(trustResult.getResponse().getContentAsString())
                .contains(IamErrors.DEVICE_STATE_CONFLICT.code());
        authenticate(admin);

        jdbc.update(
                "update sys.iam_device_cert set not_after = ? where device_id = ? and fingerprint = ? and status = 'VALID'",
                OffsetDateTime.now(clock).plusDays(1),
                device.id(),
                issued.fingerprint());
        var renewed = renewThroughApi(issued.fingerprint());

        assertThat(renewed.deviceNo()).isEqualTo(device.deviceNo());
        assertThat(renewed.deviceKind()).isEqualTo(device.deviceKind());
        assertThat(renewed.mode()).isEqualTo(device.mode());
        assertThat(renewed.renewAt()).isEqualTo(renewed.notAfter().minusDays(30));
        assertThat(
                        jdbc.queryForObject(
                                "select count(*) from sys.iam_device_cert where device_id = ? and status = 'VALID'",
                                Integer.class,
                                device.id()))
                .isEqualTo(1);
        assertThat(
                        jdbc.queryForObject(
                                "select status from sys.iam_device_cert where device_id = ? and fingerprint = ?",
                                String.class,
                                device.id(),
                                issued.fingerprint()))
                .isEqualTo("SUPERSEDED");

        var terminal =
                new TerminalContext(
                        device.id(),
                        device.deviceNo(),
                        device.deviceKind(),
                        device.mode(),
                        device.ownerOrgId(),
                        device.ownerUserId(),
                        "ACTIVE",
                        renewed.fingerprint());
        var authentication =
                UsernamePasswordAuthenticationToken.authenticated(
                        currentPrincipal(admin), null, currentPrincipal(admin).getAuthorities());
        authentication.setDetails(terminal);
        SecurityContextHolder.getContext().setAuthentication(authentication);

        terminals.disable(device.id(), new VersionCommand(3));
        assertThat(
                        jdbc.queryForObject(
                                "select status from sys.iam_device where id = ?",
                                String.class,
                                device.id()))
                .isEqualTo("DISABLED");
        assertThat(
                        jdbc.queryForObject(
                                "select status from sys.iam_device_cert where device_id = ? and fingerprint = ?",
                                String.class,
                                device.id(),
                                renewed.fingerprint()))
                .isEqualTo("REVOKED");

        terminals.requestWipe(device.id(), new VersionCommand(4));
        assertThat(
                        jdbc.queryForObject(
                                "select status from sys.iam_device where id = ?",
                                String.class,
                                device.id()))
                .isEqualTo("WIPE_PENDING");
        org.assertj.core.api.Assertions.assertThatThrownBy(terminals::confirmWiped)
                .isInstanceOf(com.plant.eam.common.api.BizException.class);
        assertThat(wipeRequest(renewed.fingerprint(), "/mapi/v1/iam/devices/wiped")).isEqualTo(401);

        assertThat(
                        jdbc.queryForObject(
                                "select status from sys.iam_device where id = ?",
                                String.class,
                                device.id()))
                .isEqualTo("WIPE_PENDING");
        assertThat(
                        jdbc.queryForObject(
                                "select count(*) from sys.iam_device_cert where device_id = ?",
                                Integer.class,
                                device.id()))
                .isEqualTo(2);
        assertThat(
                        jdbc.queryForObject(
                                "select count(*) from sys.aud_log where doc_id = ? and action in ('iam.device.register', 'iam.device.enroll-code', 'iam.device.enroll', 'iam.device.renew', 'iam.device.disable', 'iam.device.wipe', 'iam.device.wiped')",
                                Integer.class,
                                device.id()))
                .isEqualTo(6);
        assertThat(wipeConfirmations(device.id())).isZero();
    }

    @Test
    @DisplayName("个人终端注册、密码登录与续期返回登记类型模式和服务器策略")
    void personalEnrollmentAndRenewalReturnCurrentServerPolicy() throws Exception {
        AdminAccount admin = createAdmin();
        authenticate(admin);
        certificates.installActiveCa(
                new ImportActiveCa(
                        "metadata ephemeral CA",
                        TEST_CA.intermediateCertificatePem(),
                        TEST_CA.rootCertificatePem(),
                        TEST_CA.intermediatePrivateKeyPem(),
                        ADMIN_PASSWORD));
        DeviceView device =
                terminals.register(
                        new RegisterDevice(
                                "TERM-METADATA-"
                                        + UUID.randomUUID()
                                                .toString()
                                                .substring(0, 8)
                                                .toUpperCase(java.util.Locale.ROOT),
                                "metadata test phone",
                                "PHONE",
                                "PERSONAL",
                                null,
                                admin.userId(),
                                "test-model",
                                "15",
                                true,
                                "ephemeral integration fixture"));
        var enrollmentCode =
                terminals.issueEnrollmentCode(
                        device.id(), new IssueEnrollmentCode(device.version()));
        String rawCode =
                enrollmentCode.payload().substring(enrollmentCode.payload().lastIndexOf(':') + 1);
        String prior =
                jdbc.queryForObject(
                        "select value from sys.cfg_param where code = ?",
                        String.class,
                        "iam.device.cert-renew-before-days");
        try {
            jdbc.update(
                    "update sys.cfg_param set value = ? where code = ?",
                    "7",
                    "iam.device.cert-renew-before-days");
            var issued = enrollThroughApi(rawCode);
            assertThat(issued.deviceKind()).isEqualTo("PHONE");
            assertThat(issued.mode()).isEqualTo("PERSONAL");
            assertThat(issued.renewAt()).isEqualTo(issued.notAfter().minusDays(7));
            var loggedIn = passwordLoginThroughApi(issued.fingerprint(), admin.username());
            assertThat(loggedIn.userId()).isEqualTo(admin.userId());
            assertThat(loggedIn.loginType()).isEqualTo("PASSWORD");
            assertThat(loggedIn.sharedSessionIdleSeconds()).isNull();
            var refreshed = refreshThroughApi(issued.fingerprint(), loggedIn.refreshToken());
            assertThat(refreshed.userId()).isEqualTo(admin.userId());
            assertThat(refreshed.loginType()).isEqualTo("PASSWORD");
            assertThat(refreshed.sharedSessionIdleSeconds()).isNull();
            jdbc.update(
                    "update sys.iam_device_cert set not_after = ? where device_id = ? and fingerprint = ? and status = 'VALID'",
                    OffsetDateTime.now(clock).plusDays(1),
                    device.id(),
                    issued.fingerprint());
            jdbc.update(
                    "update sys.cfg_param set value = ? where code = ?",
                    "15",
                    "iam.device.cert-renew-before-days");
            var renewed = renewThroughApi(issued.fingerprint());
            assertThat(renewed.deviceKind()).isEqualTo("PHONE");
            assertThat(renewed.mode()).isEqualTo("PERSONAL");
            assertThat(renewed.renewAt()).isEqualTo(renewed.notAfter().minusDays(15));
            assertThat(
                            jdbc.queryForObject(
                                    "select status from sys.iam_device_cert where device_id = ? and fingerprint = ?",
                                    String.class,
                                    device.id(),
                                    issued.fingerprint()))
                    .isEqualTo("SUPERSEDED");
            assertThat(
                            jdbc.queryForObject(
                                    "select count(*) from sys.iam_device_cert where device_id = ? and status = 'VALID'",
                                    Integer.class,
                                    device.id()))
                    .isEqualTo(1);
            authenticate(admin);
            long version =
                    jdbc.queryForObject(
                            "select version from sys.iam_device where id=?",
                            Long.class,
                            device.id());
            terminals.requestWipe(device.id(), new VersionCommand(Math.toIntExact(version)));
            String path = "/mapi/v1/iam/devices/wiped";
            assertThat(wipeRequest(renewed.fingerprint(), "/mapi/v1/sync/status")).isEqualTo(403);
            assertThat(wipeRequest(issued.fingerprint(), path)).isEqualTo(401);
            assertThat(wipeRequest(renewed.fingerprint(), path)).isEqualTo(204);
            assertThat(
                            jdbc.queryForObject(
                                    "select status from sys.iam_device where id=?",
                                    String.class,
                                    device.id()))
                    .isEqualTo("WIPED");
            // A08：撤证后不能仅凭旧证再次进入。模拟同时到达且已过过滤器的第二个请求。
            assertThat(wipeRequest(renewed.fingerprint(), path)).isEqualTo(403);
            var duplicate =
                    UsernamePasswordAuthenticationToken.authenticated(
                            currentPrincipal(admin),
                            null,
                            currentPrincipal(admin).getAuthorities());
            duplicate.setDetails(
                    new TerminalContext(
                            device.id(),
                            device.deviceNo(),
                            device.deviceKind(),
                            device.mode(),
                            device.ownerOrgId(),
                            device.ownerUserId(),
                            "WIPE_PENDING",
                            renewed.fingerprint()));
            SecurityContextHolder.getContext().setAuthentication(duplicate);
            terminals.confirmWiped();
            assertThat(wipeRequest(renewed.fingerprint(), "/mapi/v1/sync/status")).isEqualTo(403);
            assertThat(wipeRequest(issued.fingerprint(), path)).isNotEqualTo(204);
            assertThat(wipeConfirmations(device.id())).isOne();
            assertThat(
                            jdbc.queryForObject(
                                    "select version from sys.iam_device where id=?",
                                    Long.class,
                                    device.id()))
                    .isEqualTo(version + 2);
        } finally {
            jdbc.update(
                    "update sys.cfg_param set value = ? where code = ?",
                    prior,
                    "iam.device.cert-renew-before-days");
        }
    }

    private int wipeRequest(String fingerprint, String path) throws Exception {
        var context = SecurityContextHolder.getContext();
        try {
            return mockMvc.perform(
                            post(path)
                                    .with(
                                            request -> {
                                                request.setRemoteAddr("127.0.0.1");
                                                return request;
                                            })
                                    .header("X-Client-Cert-Fingerprint", fingerprint))
                    .andReturn()
                    .getResponse()
                    .getStatus();
        } finally {
            SecurityContextHolder.setContext(context);
        }
    }

    private int wipeConfirmations(UUID device) {
        return jdbc.queryForObject(
                "select count(*) from sys.aud_log where doc_id=? and action='iam.device.wiped'",
                Integer.class,
                device);
    }

    private EnrollmentResponse enrollThroughApi(String rawCode) throws Exception {
        String requestBody =
                objectMapper.writeValueAsString(
                        new MobileDeviceController.EnrollRequest(
                                rawCode,
                                TerminalCertificateFixtures.csr(
                                        TerminalCertificateFixtures.keyPair()),
                                "test-model",
                                "15",
                                true));
        var previousContext = SecurityContextHolder.getContext();
        try {
            var result =
                    mockMvc.perform(
                                    post("/mapi/v1/iam/devices/enroll")
                                            .with(
                                                    request -> {
                                                        request.setRemoteAddr("127.0.0.1");
                                                        return request;
                                                    })
                                            .contentType(MediaType.APPLICATION_JSON)
                                            .content(requestBody))
                            .andReturn();
            assertThat(result.getResponse().getStatus()).isEqualTo(200);
            return objectMapper.readValue(
                    result.getResponse().getContentAsByteArray(), EnrollmentResponse.class);
        } finally {
            SecurityContextHolder.setContext(previousContext);
        }
    }

    private EnrollmentResponse renewThroughApi(String fingerprint) throws Exception {
        String requestBody =
                objectMapper.writeValueAsString(
                        new MobileDeviceController.RenewRequest(
                                TerminalCertificateFixtures.csr(
                                        TerminalCertificateFixtures.keyPair())));
        var previousContext = SecurityContextHolder.getContext();
        try {
            var result =
                    mockMvc.perform(
                                    post("/mapi/v1/iam/devices/renew")
                                            .with(
                                                    request -> {
                                                        request.setRemoteAddr("127.0.0.1");
                                                        return request;
                                                    })
                                            .header("X-Client-Cert-Fingerprint", fingerprint)
                                            .contentType(MediaType.APPLICATION_JSON)
                                            .content(requestBody))
                            .andReturn();
            assertThat(result.getResponse().getStatus()).isEqualTo(200);
            return objectMapper.readValue(
                    result.getResponse().getContentAsByteArray(), EnrollmentResponse.class);
        } finally {
            SecurityContextHolder.setContext(previousContext);
        }
    }

    private MobileAuthController.TokenResponse passwordLoginThroughApi(
            String fingerprint, String username) throws Exception {
        String requestBody =
                objectMapper.writeValueAsString(
                        new MobileAuthController.PasswordLoginRequest(username, ADMIN_PASSWORD));
        return mobileTokenThroughApi("/mapi/v1/iam/auth/login", fingerprint, requestBody);
    }

    private MobileAuthController.TokenResponse refreshThroughApi(
            String fingerprint, String refreshToken) throws Exception {
        String requestBody =
                objectMapper.writeValueAsString(
                        new MobileAuthController.RefreshRequest(refreshToken));
        return mobileTokenThroughApi("/mapi/v1/iam/auth/refresh", fingerprint, requestBody);
    }

    private MobileAuthController.TokenResponse mobileTokenThroughApi(
            String path, String fingerprint, String requestBody) throws Exception {
        var previousContext = SecurityContextHolder.getContext();
        try {
            var result =
                    mockMvc.perform(
                                    post(path)
                                            .with(
                                                    request -> {
                                                        request.setRemoteAddr("127.0.0.1");
                                                        return request;
                                                    })
                                            .header("X-Client-Cert-Fingerprint", fingerprint)
                                            .contentType(MediaType.APPLICATION_JSON)
                                            .content(requestBody))
                            .andReturn();
            assertThat(result.getResponse().getStatus()).isEqualTo(200);
            byte[] responseBody = result.getResponse().getContentAsByteArray();
            return objectMapper.readValue(responseBody, MobileAuthController.TokenResponse.class);
        } finally {
            SecurityContextHolder.setContext(previousContext);
        }
    }

    private AdminAccount createAdmin() {
        String typeCode = "T" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        jdbc.update(
                "insert into sys.org_type (id, code, name) values (?, ?, ?)",
                UUID.randomUUID(),
                typeCode,
                typeCode);
        UUID orgId = UUID.randomUUID();
        String unitCode = "U" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        jdbc.update(
                "insert into sys.org_unit (id, path, depth, code, name, type_code, status) values (?, ?, 1, ?, ?, ?, 'ACTIVE')",
                orgId,
                "/" + orgId + "/",
                unitCode,
                unitCode,
                typeCode);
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
        jdbc.update(
                "insert into sys.iam_user (id, created_at, updated_at, version, username, person_id, user_type, status, password_hash, password_changed_at, must_change_password, failed_count) values (?, ?, ?, 0, ?, ?, 'INTERNAL', 'ACTIVE', ?, ?, false, 0)",
                userId,
                now,
                now,
                "admin-" + employeeNo,
                personId,
                passwordEncoder.encode(ADMIN_PASSWORD),
                now);
        return new AdminAccount(userId, personId, orgId, "admin-" + employeeNo);
    }

    private void authenticate(AdminAccount admin) {
        UserPrincipal principal = currentPrincipal(admin);
        SecurityContextHolder.getContext()
                .setAuthentication(
                        UsernamePasswordAuthenticationToken.authenticated(
                                principal, null, principal.getAuthorities()));
    }

    private UserPrincipal currentPrincipal(AdminAccount admin) {
        return new UserPrincipal(
                admin.userId(),
                admin.personId(),
                admin.orgId(),
                admin.username(),
                false,
                List.of("ops:device:manage"));
    }

    private record AdminAccount(UUID userId, UUID personId, UUID orgId, String username) {}
}
