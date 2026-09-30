package com.plant.eam.iam.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.BinaryBitmap;
import com.google.zxing.DecodeHintType;
import com.google.zxing.MultiFormatReader;
import com.google.zxing.RGBLuminanceSource;
import com.google.zxing.Result;
import com.google.zxing.common.HybridBinarizer;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.api.SensitiveFieldApi;
import com.plant.eam.iam.app.MobileAuthenticationService;
import com.plant.eam.iam.app.MobileAuthenticationService.TokenPair;
import com.plant.eam.iam.security.TerminalContext;
import com.plant.eam.support.DemoIntegrationTest;
import com.plant.eam.support.PostgresTestSupport;
import java.awt.image.BufferedImage;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.ObjectMapper;

@DemoIntegrationTest
@DisplayName("AC-IAM-002 个人二维码卡片签发、重发和快速登录")
class AC_IAM_002_QrCardIssuanceTest extends PostgresTestSupport {

    private static final String TEST_IP = "192.0.2.82";
    private static final String TEST_AGENT = "AC-IAM-002 QR card integration test";
    private static final double CR80_WIDTH_POINTS = 85.6 * 72.0 / 25.4;
    private static final double CR80_HEIGHT_POINTS = 54.0 * 72.0 / 25.4;

    @Autowired private MockMvc mockMvc;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PasswordEncoder passwordEncoder;
    @Autowired private SensitiveFieldApi sensitiveFields;
    @Autowired private MobileAuthenticationService mobileAuthentication;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private Clock clock;

    @Test
    @DisplayName("仅有账号管理权限可签发 no-store CR80 卡片，重发后旧二维码失效")
    void issuesPrivateCardAndInvalidatesPreviousQrOnReissue() throws Exception {
        Fixture fixture = fixture();
        MockHttpSession observerSession = authenticatedSession(fixture.observer());
        MvcResult denied = issue(fixture.target().id(), 0, observerSession).andReturn();
        assertThat(denied.getResponse().getStatus())
                .as("未授权响应体: " + denied.getResponse().getContentAsString())
                .isEqualTo(403);
        assertThat(version(fixture.target().id())).isZero();
        assertThat(qrHmac(fixture.target().id())).isNull();

        MockHttpSession adminSession = authenticatedSession(fixture.admin());
        MvcResult firstResponse =
                issue(fixture.target().id(), 0, adminSession)
                        .andExpect(status().isOk())
                        .andExpect(
                                header().string(
                                                "Cache-Control",
                                                org.hamcrest.Matchers.containsString("no-store")))
                        .andReturn();
        assertThat(firstResponse.getResponse().getContentType())
                .startsWith(MediaType.APPLICATION_PDF_VALUE);
        DecodedCard firstCard = decode(firstResponse.getResponse().getContentAsByteArray());
        String visibleText = firstCard.text().replaceAll("\\s+", "");
        assertThat(visibleText).contains(fixture.target().name(), fixture.target().employeeNo());
        assertThat(firstCard.text()).doesNotContain(firstCard.payload());
        assertThat(firstCard.payload()).matches("EAM1:USR:[0-9a-f]{32}");
        assertThat(Math.abs(firstCard.widthPoints() - CR80_WIDTH_POINTS)).isLessThan(0.5);
        assertThat(Math.abs(firstCard.heightPoints() - CR80_HEIGHT_POINTS)).isLessThan(0.5);
        assertStoredQr(fixture.target().id(), firstCard.payload());
        assertThat(version(fixture.target().id())).isEqualTo(1);

        MvcResult secondResponse =
                issue(fixture.target().id(), 1, adminSession)
                        .andExpect(status().isOk())
                        .andExpect(
                                header().string(
                                                "Cache-Control",
                                                org.hamcrest.Matchers.containsString("no-store")))
                        .andReturn();
        DecodedCard secondCard = decode(secondResponse.getResponse().getContentAsByteArray());
        assertThat(secondCard.payload()).isNotEqualTo(firstCard.payload());
        assertStoredQr(fixture.target().id(), secondCard.payload());
        assertThat(version(fixture.target().id())).isEqualTo(2);

        TerminalContext terminal = sharedTerminal(fixture.orgId());
        assertThatThrownBy(
                        () ->
                                mobileAuthentication.quickLogin(
                                        terminal,
                                        "QR",
                                        firstCard.payload(),
                                        "123456",
                                        "192.0.2.83",
                                        TEST_AGENT))
                .isInstanceOf(BizException.class);
        TokenPair tokens =
                mobileAuthentication.quickLogin(
                        terminal, "QR", secondCard.payload(), "123456", "192.0.2.84", TEST_AGENT);
        assertThat(tokens.userId()).isEqualTo(fixture.target().id());
        assertThat(tokens.loginType()).isEqualTo("QR_PIN");

        assertThat(
                        jdbc.queryForObject(
                                "select count(*) from sys.aud_log where action = 'iam.user.qr.issue' and doc_id = ?",
                                Integer.class,
                                fixture.target().id()))
                .isEqualTo(2);
        String auditDetail =
                jdbc.queryForObject(
                        "select coalesce(string_agg(coalesce(detail::text, '') || summary, ' '), '') from sys.aud_log where action = 'iam.user.qr.issue' and doc_id = ?",
                        String.class,
                        fixture.target().id());
        assertThat(auditDetail).doesNotContain(firstCard.payload(), secondCard.payload());
        assertThat(
                        jdbc.queryForObject(
                                "select count(*) from sys.prt_job where created_by = ?",
                                Integer.class,
                                fixture.admin().id()))
                .isZero();
        assertThat(
                        jdbc.queryForObject(
                                "select count(*) from sys.prt_log where doc_type = 'IAM_USER' and doc_id = ?",
                                Integer.class,
                                fixture.target().id()))
                .isZero();
    }

    private org.springframework.test.web.servlet.ResultActions issue(
            UUID userId, int expectedVersion, MockHttpSession session) throws Exception {
        return mockMvc.perform(
                post("/api/v1/iam/users/{id}/actions/issue-qr", userId)
                        .session(session)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(
                                objectMapper.writeValueAsString(
                                        Map.of("version", expectedVersion))));
    }

    private void assertStoredQr(UUID userId, String payload) throws Exception {
        String[] hashes =
                jdbc.queryForObject(
                        "select qr_token_hmac, qr_token_sha from sys.iam_user where id = ?",
                        (rs, rowNum) -> new String[] {rs.getString(1), rs.getString(2)},
                        userId);
        assertThat(hashes[0]).isEqualTo(sensitiveFields.protect(payload).hash());
        assertThat(hashes[1]).isEqualTo(sha256(payload));
        assertThat(hashes).doesNotContain(payload);
    }

    private DecodedCard decode(byte[] pdf) throws Exception {
        assertThat(pdf).startsWith("%PDF-".getBytes(StandardCharsets.US_ASCII));
        try (var document = Loader.loadPDF(pdf)) {
            assertThat(document.getNumberOfPages()).isEqualTo(1);
            var page = document.getPage(0);
            var mediaBox = page.getMediaBox();
            String text = new PDFTextStripper().getText(document);
            BufferedImage image = new PDFRenderer(document).renderImageWithDPI(0, 300);
            int[] pixels =
                    image.getRGB(
                            0, 0, image.getWidth(), image.getHeight(), null, 0, image.getWidth());
            var source = new RGBLuminanceSource(image.getWidth(), image.getHeight(), pixels);
            var bitmap = new BinaryBitmap(new HybridBinarizer(source));
            Map<DecodeHintType, Object> hints =
                    Map.of(
                            DecodeHintType.POSSIBLE_FORMATS,
                            List.of(BarcodeFormat.QR_CODE),
                            DecodeHintType.TRY_HARDER,
                            Boolean.TRUE);
            Result result = new MultiFormatReader().decode(bitmap, hints);
            return new DecodedCard(
                    text, result.getText(), mediaBox.getWidth(), mediaBox.getHeight());
        }
    }

    private Fixture fixture() {
        String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        String typeCode = "QR_" + suffix;
        UUID orgId = UUID.randomUUID();
        OffsetDateTime now = OffsetDateTime.now(clock);
        jdbc.update(
                "insert into sys.org_type (code, name, sort, enabled) values (?, ?, 0, true)",
                typeCode,
                typeCode);
        jdbc.update(
                "insert into sys.org_unit (id, parent_id, path, depth, code, name, type_code, sort, status, created_at, updated_at, version) values (?, null, ?, 1, ?, ?, ?, 0, 'ACTIVE', ?, ?, 0)",
                orgId,
                "/" + orgId + "/",
                typeCode,
                typeCode,
                typeCode,
                now,
                now);
        TestAccount target = createAccount("target", suffix, orgId, now);
        TestAccount admin = createAccount("admin", suffix, orgId, now);
        TestAccount observer = createAccount("observer", suffix, orgId, now);

        UUID roleId = UUID.randomUUID();
        jdbc.update(
                "insert into sys.auth_role (id, created_at, updated_at, version, code, name, builtin, enabled) values (?, ?, ?, 0, ?, ?, false, true)",
                roleId,
                now,
                now,
                "IAM_QR_TEST_" + suffix,
                "二维码签发测试管理员 " + suffix);
        jdbc.update(
                "insert into sys.auth_role_permission (role_id, permission_code) values (?, 'sys:user:edit')",
                roleId);
        jdbc.update(
                "insert into sys.auth_user_role (id, created_at, updated_at, version, user_id, role_id, valid_from, reason) values (?, ?, ?, 0, ?, ?, ?, ?)",
                UUID.randomUUID(),
                now,
                now,
                admin.id(),
                roleId,
                LocalDate.ofInstant(clock.instant(), ZoneId.of("Asia/Shanghai")),
                "AC-IAM-002 QR card integration fixture");
        return new Fixture(orgId, target, admin, observer);
    }

    private TestAccount createAccount(String role, String suffix, UUID orgId, OffsetDateTime now) {
        UUID personId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();
        String username = "qr-" + role + "-" + suffix;
        String employeeNo = "EMP_QR_" + role + "_" + suffix;
        String name = "测试人员" + role + suffix;
        jdbc.update(
                "insert into sys.org_person (id, emp_no, name, person_type, org_unit_id, status, created_at, updated_at, version) values (?, ?, ?, 'EMPLOYEE', ?, 'ACTIVE', ?, ?, 0)",
                personId,
                employeeNo,
                name,
                orgId,
                now,
                now);
        String password = "Temp-" + UUID.randomUUID() + "a1!";
        jdbc.update(
                "insert into sys.iam_user (id, username, person_id, user_type, status, password_hash, password_changed_at, must_change_password, failed_count, pin_hash, created_at, updated_at, version) values (?, ?, ?, 'INTERNAL', 'ACTIVE', ?, ?, false, 0, ?, ?, ?, 0)",
                userId,
                username,
                personId,
                passwordEncoder.encode(password),
                now,
                passwordEncoder.encode("123456"),
                now,
                now);
        return new TestAccount(userId, username, password, name, employeeNo);
    }

    private MockHttpSession authenticatedSession(TestAccount account) throws Exception {
        MvcResult result =
                mockMvc.perform(
                                post("/api/v1/iam/auth/login")
                                        .with(csrf())
                                        .header("X-Test-Remote-Addr", TEST_IP)
                                        .header("User-Agent", TEST_AGENT)
                                        .contentType(MediaType.APPLICATION_JSON)
                                        .content(
                                                objectMapper.writeValueAsString(
                                                        Map.of(
                                                                "username", account.username(),
                                                                "password", account.password()))))
                        .andExpect(status().isOk())
                        .andReturn();
        return (MockHttpSession) result.getRequest().getSession(false);
    }

    private int version(UUID userId) {
        return jdbc.queryForObject(
                "select version from sys.iam_user where id = ?", Integer.class, userId);
    }

    private String qrHmac(UUID userId) {
        return jdbc.queryForObject(
                "select qr_token_hmac from sys.iam_user where id = ?", String.class, userId);
    }

    private TerminalContext sharedTerminal(UUID ownerOrgId) {
        UUID deviceId = UUID.randomUUID();
        String deviceNo = "QR-TERM-" + UUID.randomUUID().toString().substring(0, 8);
        jdbc.update(
                "insert into sys.iam_device (id, device_no, name, device_kind, mode, owner_org_id, status) values (?, ?, ?, 'EX_PAD', 'SHARED', ?, 'ACTIVE')",
                deviceId,
                deviceNo,
                deviceNo,
                ownerOrgId);
        return new TerminalContext(
                deviceId, deviceNo, "EX_PAD", "SHARED", ownerOrgId, null, "ACTIVE", "f".repeat(64));
    }

    private static String sha256(String value) throws Exception {
        return HexFormat.of()
                .formatHex(
                        MessageDigest.getInstance("SHA-256")
                                .digest(value.getBytes(StandardCharsets.UTF_8)));
    }

    private record TestAccount(
            UUID id, String username, String password, String name, String employeeNo) {}

    private record Fixture(
            UUID orgId, TestAccount target, TestAccount admin, TestAccount observer) {}

    private record DecodedCard(
            String text, String payload, float widthPoints, float heightPoints) {}
}
