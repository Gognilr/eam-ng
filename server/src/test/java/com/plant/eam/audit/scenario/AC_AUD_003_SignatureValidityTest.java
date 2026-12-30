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
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

@DemoIntegrationTest
@Transactional
class AC_AUD_003_SignatureValidityTest extends PostgresTestSupport {
    @Autowired SignatureService service;
    @Autowired ObjectMapper json;
    @MockitoBean SignatureIdentityPort identity;
    @MockitoBean SignatureScopePort scope;
    @MockitoBean SignatureFilePort files;
    @MockitoBean SignatureSamplePort samples;

    @MockitoBean(name = "auditTestSignatureContent")
    SignableContentProvider content;

    @Test
    @DisplayName("AC-AUD-003 受控单据签名后内容变化显示已失效；未通过再认证不写签名")
    void contentChangesInvalidateSignature() {
        UUID document = UUID.randomUUID();
        when(identity.current())
                .thenReturn(
                        new SignatureIdentityPort.Actor(
                                UUID.randomUUID(), UUID.randomUUID(), "测试签名人"));
        when(identity.verifyPassword("test-proof")).thenReturn(true);
        when(content.docType()).thenReturn("AUD_TEST");
        when(content.signableContent(document, "APPROVE_SIGNED"))
                .thenReturn(json.readTree("{\"work\":\"before\"}"));
        UUID signature =
                service.sign(
                        new SignRequest(
                                "AUD_TEST",
                                document,
                                "APPROVE_SIGNED",
                                "PASSWORD",
                                "test-proof",
                                null,
                                null,
                                null,
                                false));
        assertThat(service.verify(signature).valid()).isTrue();
        when(content.signableContent(document, "APPROVE_SIGNED"))
                .thenReturn(json.readTree("{\"work\":\"after\"}"));
        assertThat(service.verify(signature).valid()).isFalse();
        assertThatThrownBy(
                        () ->
                                service.sign(
                                        new SignRequest(
                                                "AUD_TEST",
                                                document,
                                                "APPROVE_SIGNED",
                                                "PASSWORD",
                                                "wrong-proof",
                                                null,
                                                null,
                                                null,
                                                false)))
                .hasMessageContaining("身份");
        verify(scope, times(2)).requireWrite("AUD_TEST", document);
    }

    @Test
    @DisplayName("AC-AUD-003 SESSION 不生成电子签名；未知内容和终端身份提供方拒绝签名")
    void sessionAndUnavailableProviders() {
        UUID document = UUID.randomUUID();
        when(identity.current())
                .thenReturn(
                        new SignatureIdentityPort.Actor(
                                UUID.randomUUID(), UUID.randomUUID(), "测试签名人"));
        when(content.docType()).thenReturn("AUD_TEST");
        assertThat(
                        service.sign(
                                new SignRequest(
                                        "AUD_TEST",
                                        document,
                                        "APPROVE",
                                        null,
                                        null,
                                        null,
                                        null,
                                        null,
                                        false)))
                .isNull();
        assertThatThrownBy(
                        () ->
                                service.sign(
                                        new SignRequest(
                                                "AUD_TEST",
                                                document,
                                                "APPROVE_SIGNED",
                                                "PIN",
                                                "proof",
                                                null,
                                                null,
                                                null,
                                                false)))
                .hasMessageContaining("身份");
        assertThatThrownBy(
                        () ->
                                service.sign(
                                        new SignRequest(
                                                "UNKNOWN",
                                                document,
                                                "APPROVE_SIGNED",
                                                "PASSWORD",
                                                "proof",
                                                null,
                                                null,
                                                null,
                                                false)))
                .hasMessageContaining("内容");
    }

    @Test
    @DisplayName("AC-AUD-003 本人再认证后按策略使用签名样；禁止签名样时拒绝")
    void sampleObeysPolicy() {
        UUID user = UUID.randomUUID(),
                person = UUID.randomUUID(),
                sample = UUID.randomUUID(),
                document = UUID.randomUUID();
        when(identity.current()).thenReturn(new SignatureIdentityPort.Actor(user, person, "测试签名人"));
        when(identity.verifyPassword("sample-proof")).thenReturn(true);
        when(content.docType()).thenReturn("AUD_TEST");
        when(content.signableContent(document, "BRIEFING"))
                .thenReturn(json.readTree("{\"work\":\"test\"}"));
        when(samples.current(person)).thenReturn(sample);
        when(files.bindSample(sample, person, "AUD_TEST", document))
                .thenReturn(new SignatureFilePort.Ink(sample, null, null));
        var request =
                new SignRequest(
                        "AUD_TEST",
                        document,
                        "BRIEFING",
                        "PASSWORD",
                        "sample-proof",
                        null,
                        null,
                        null,
                        true);
        var id = service.sign(request);
        assertThat(service.verify(id).inkSource()).isEqualTo("SAMPLE");
        assertThat(service.verify(id).signerUserId()).isEqualTo(user);
        assertThat(request.toString()).doesNotContain("sample-proof");
        assertThatThrownBy(
                        () ->
                                service.sign(
                                        new SignRequest(
                                                "AUD_TEST",
                                                document,
                                                "APPROVE_SIGNED",
                                                "PASSWORD",
                                                "sample-proof",
                                                null,
                                                null,
                                                null,
                                                true)))
                .hasMessageContaining("笔迹");
    }
}
