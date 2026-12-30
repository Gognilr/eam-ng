package com.plant.eam.audit.scenario;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.plant.eam.audit.api.SignRequest;
import com.plant.eam.audit.app.SignatureService;
import com.plant.eam.audit.spi.*;
import com.plant.eam.support.DemoIntegrationTest;
import com.plant.eam.support.PostgresTestSupport;
import java.util.UUID;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

@DemoIntegrationTest
@Transactional
class AC_AUD_004_FieldSignatureTest extends PostgresTestSupport {
    @Autowired SignatureService service;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;
    @MockitoBean SignatureIdentityPort identity;
    @MockitoBean SignatureScopePort scope;
    @MockitoBean SignatureFilePort files;

    // 同一准入实现还提供项目准入查询，替换测试身份端口时保留该接口。
    @MockitoBean(extraInterfaces = com.plant.eam.contractor.api.ProjectAdmissionApi.class)
    FieldSignatureIdentityPort field;

    @MockitoBean(name = "auditTestSignatureContent")
    SignableContentProvider content;

    @Test
    @DisplayName("AC-AUD-004 受控准入证提供方验证本人后现场手写并记录当前登录见证人")
    void verifiedPassLiveInkAndWitnessRequired() {
        UUID user = UUID.randomUUID();
        UUID person = UUID.randomUUID();
        UUID document = UUID.randomUUID();
        UUID image = UUID.randomUUID();
        UUID ink = UUID.randomUUID();
        when(identity.current())
                .thenReturn(new SignatureIdentityPort.Actor(user, UUID.randomUUID(), "测试见证人"));
        when(content.docType()).thenReturn("AUD_TEST");
        when(content.signableContent(document, "BRIEFING"))
                .thenReturn(json.readTree("{\"work\":\"test\"}"));
        when(field.verifyPass("verified-pass"))
                .thenReturn(new FieldSignatureIdentityPort.Person(person, "测试现场人员"));
        when(files.bindLive(image, ink, "AUD_TEST", document))
                .thenReturn(new SignatureFilePort.Ink(image, ink, "a".repeat(64)));
        when(files.inkHash(ink)).thenReturn("a".repeat(64));
        var request =
                new SignRequest(
                        "AUD_TEST",
                        document,
                        "BRIEFING",
                        "PASS_QR",
                        null,
                        "verified-pass",
                        image,
                        ink,
                        false);
        UUID signature = service.sign(request);
        assertThat(
                        jdbc.queryForObject(
                                "select witness_user_id from sys.aud_signature where id = ?",
                                UUID.class,
                                signature))
                .isEqualTo(user);
        assertThat(
                        jdbc.queryForObject(
                                "select signer_field_person_id from sys.aud_signature where id = ?",
                                UUID.class,
                                signature))
                .isEqualTo(person);
        assertThat(service.verify(signature).valid()).isTrue();
        assertThatThrownBy(
                        () ->
                                service.sign(
                                        new SignRequest(
                                                "AUD_TEST",
                                                document,
                                                "BRIEFING",
                                                "PASS_QR",
                                                null,
                                                "invalid-pass",
                                                image,
                                                ink,
                                                false)))
                .hasMessageContaining("身份");
        assertThatThrownBy(
                        () ->
                                service.sign(
                                        new SignRequest(
                                                "AUD_TEST",
                                                document,
                                                "BRIEFING",
                                                "PASS_QR",
                                                null,
                                                "verified-pass",
                                                null,
                                                null,
                                                true)))
                .hasMessageContaining("笔迹");
        when(files.inkHash(ink)).thenReturn("b".repeat(64));
        assertThat(service.verify(signature).valid()).isFalse();
    }
}
