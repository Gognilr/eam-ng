package com.plant.eam.audit.scenario;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.plant.eam.audit.api.*;
import com.plant.eam.audit.spi.SignableContentProvider;
import com.plant.eam.authz.api.DataScopeChecker;
import com.plant.eam.support.*;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.util.*;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.*;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

@DemoIntegrationTest
class AC_AUD_003_OwnSignatureSampleTest extends DemoScenarioSupport {
    @Autowired SignatureApi signatures;
    @Autowired DataScopeChecker scopes;
    @MockitoBean SignableContentProvider content;

    @Test
    @DisplayName("AC-AUD-003 普通用户无人员范围仍可在授权单据使用本人签名样，不放宽人员范围")
    void ownSampleWorksWithinDocumentScopeWithoutPersonScope() throws Exception {
        var users = createDemoUsers();
        var session = login(users.authorUsername(), users.authorPassword());
        var document = createRequest(users, session);
        var sample = upload(session);
        replace(session, sample, users.authorPassword(), 200);
        UUID person =
                jdbcTemplate.queryForObject(
                        "select person_id from sys.iam_user where id=?",
                        UUID.class,
                        users.authorUserId());
        var context = (SecurityContext) session.getAttribute("SPRING_SECURITY_CONTEXT");
        assertThat(context).isNotNull();
        SecurityContextHolder.setContext(context);
        try {
            assertThatThrownBy(() -> scopes.requireRead("ORG_PERSON", person))
                    .hasMessageContaining("不存在");
            when(content.docType()).thenReturn("DEMO_REQ");
            when(content.signableContent(document, "BRIEFING"))
                    .thenReturn(objectMapper.readTree("{\"work\":\"controlled-example\"}"));
            var id =
                    signatures.sign(
                            new SignRequest(
                                    "DEMO_REQ",
                                    document,
                                    "BRIEFING",
                                    "PASSWORD",
                                    users.authorPassword(),
                                    null,
                                    null,
                                    null,
                                    true));
            assertThat(signatures.verify(id).valid()).isTrue();
            assertThat(signatures.verify(id).imageFileId()).isEqualTo(sample);
            assertThat(scopes.canRead("ORG_PERSON", person)).isFalse();
            assertThat(scopes.canRead("DEMO_REQ", document)).isTrue();
            assertThatThrownBy(() -> scopes.requireRead("ORG_PERSON", person))
                    .hasMessageContaining("不存在");
        } finally {
            SecurityContextHolder.clearContext();
        }
        mockMvc.perform(get("/api/v1/file/files/{id}/content", sample).session(session))
                .andExpect(status().isOk());
    }

    @Test
    @DisplayName("AC-AUD-003 真实身份与文件适配器仅允许本人再认证重签，旧引用软移除")
    void ownSampleUsesAuthenticatedPersonAndRetainsOldEvidence() throws Exception {
        var users = createDemoUsers();
        var session = login(users.authorUsername(), users.authorPassword());
        UUID first = upload(session);
        replace(session, first, "incorrect-test-proof", 422);
        replace(session, first, users.authorPassword(), 200);
        var current =
                mockMvc.perform(get("/api/v1/audit/signature-samples/me").session(session))
                        .andExpect(status().isOk())
                        .andReturn();
        assertThat(
                        objectMapper
                                .readTree(current.getResponse().getContentAsString())
                                .path("imageFileId")
                                .asString())
                .isEqualTo(first.toString());
        UUID second = upload(session);
        replace(session, second, users.authorPassword(), 200);
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select count(*) from sys.file_ref where file_id=? and removed=true",
                                Integer.class,
                                first))
                .isEqualTo(1);
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select count(*) from sys.file_object where id=?",
                                Integer.class,
                                first))
                .isEqualTo(1);
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select signature_sample_file_id from sys.org_person where id=(select person_id from sys.iam_user where id=?)",
                                UUID.class,
                                users.authorUserId()))
                .isEqualTo(second);
        var other = login(users.approverUsername(), users.approverPassword());
        replace(other, second, users.approverPassword(), 404);
    }

    private UUID upload(MockHttpSession session) throws Exception {
        var bytes = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(32, 16, BufferedImage.TYPE_INT_ARGB), "png", bytes);
        var result =
                mockMvc.perform(
                                multipart("/api/v1/file/files")
                                        .file(
                                                new MockMultipartFile(
                                                        "file",
                                                        "test-signature.png",
                                                        "image/png",
                                                        bytes.toByteArray()))
                                        .param("category", "SIGNATURE")
                                        .session(session)
                                        .with(csrf()))
                        .andExpect(status().isOk())
                        .andReturn();
        return UUID.fromString(
                objectMapper
                        .readTree(result.getResponse().getContentAsString())
                        .path("id")
                        .asString());
    }

    private void replace(MockHttpSession session, UUID image, String password, int expected)
            throws Exception {
        mockMvc.perform(
                        put("/api/v1/audit/signature-samples/me")
                                .session(session)
                                .with(csrf())
                                .contentType("application/json")
                                .content(
                                        objectMapper.writeValueAsString(
                                                Map.of(
                                                        "imageFileId",
                                                        image,
                                                        "password",
                                                        password))))
                .andExpect(status().is(expected));
    }
}
