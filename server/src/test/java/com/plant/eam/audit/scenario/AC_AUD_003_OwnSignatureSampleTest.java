package com.plant.eam.audit.scenario;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.plant.eam.audit.api.*;
import com.plant.eam.audit.spi.SignableContentProvider;
import com.plant.eam.audit.spi.SignatureFilePort;
import com.plant.eam.authz.api.DataScopeChecker;
import com.plant.eam.support.*;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.*;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

@DemoIntegrationTest
class AC_AUD_003_OwnSignatureSampleTest extends DemoScenarioSupport {
    @Autowired SignatureApi signatures;
    @Autowired SignatureFilePort files;
    @Autowired DataScopeChecker scopes;

    @MockitoBean(name = "demoRequestSignatureContent")
    SignableContentProvider content;

    @Test
    @DisplayName("AC-AUD-003 普通用户无人员范围仍可在授权单据使用本人签名样，不放宽人员范围")
    void ownSampleWorksWithinDocumentScopeWithoutPersonScope() throws Exception {
        var users = createDemoUsers();
        var session = login(users.authorUsername(), users.authorPassword());
        var document = createRequest(users, session);
        var sample = upload(session);
        replace(session, sample, users.authorPassword(), 200);
        mockMvc.perform(get("/api/v1/file/files/{id}/content", sample).session(session))
                .andExpect(status().isNotFound());
        UUID person =
                jdbcTemplate.queryForObject(
                        "select person_id from sys.iam_user where id=?",
                        UUID.class,
                        users.authorUserId());
        var context = (SecurityContext) session.getAttribute("SPRING_SECURITY_CONTEXT");
        assertThat(context).isNotNull();
        UUID id;
        SecurityContextHolder.setContext(context);
        try {
            assertThatThrownBy(() -> scopes.requireRead("ORG_PERSON", person))
                    .hasMessageContaining("不存在");
            when(content.docType()).thenReturn("DEMO_REQ");
            when(content.signableContent(document, "BRIEFING"))
                    .thenReturn(objectMapper.readTree("{\"work\":\"controlled-example\"}"));
            id =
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

        replace(session, upload(session), users.authorPassword(), 200);
        SecurityContextHolder.setContext(context);
        try {
            var signed = signatures.verify(id);
            assertThat(signed.valid()).isTrue();
            assertThat(signed.imageFileId()).isEqualTo(sample);
            assertThatThrownBy(() -> files.bindSample(sample, person, "DEMO_REQ", document))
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
        replace(session, first, users.authorPassword(), 404);
        mockMvc.perform(get("/api/v1/file/files/{id}/content", first).session(session))
                .andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("AC-AUD-003 他人临时文件、错分类、过期文件及坏图均不能替换本人签名样")
    void rejectedSamplesLeaveCurrentSampleIntact(@TempDir Path dir) throws Exception {
        var users = createDemoUsers();
        var session = login(users.authorUsername(), users.authorPassword());
        var other = login(users.approverUsername(), users.approverPassword());
        var original = upload(session);
        var otherPerson =
                jdbcTemplate.queryForObject(
                        "select person_id from sys.iam_user where id=?",
                        UUID.class,
                        users.approverUserId());
        SecurityContextHolder.setContext(
                (SecurityContext) session.getAttribute("SPRING_SECURITY_CONTEXT"));
        try {
            assertThatThrownBy(() -> files.bindOwnSample(original, otherPerson))
                    .hasMessageContaining("不存在");
        } finally {
            SecurityContextHolder.clearContext();
        }
        replace(session, original, users.authorPassword(), 200);
        var expired = upload(session);
        jdbcTemplate.update("update sys.file_object set status='EXPIRED' where id=?", expired);
        var jpeg =
                upload(
                        session,
                        "SIGNATURE",
                        new MockMultipartFile("file", "sample.jpg", "image/jpeg", sampleJpeg()));
        for (var rejected :
                List.of(
                        upload(other),
                        uploadPng(session, "PHOTO"),
                        expired,
                        jpeg,
                        damagedPng(dir, users.authorUserId()))) {
            replace(session, rejected, users.authorPassword(), 404);
            assertThat(
                            jdbcTemplate.queryForObject(
                                    "select status from sys.file_object where id=? and version=0",
                                    String.class,
                                    rejected))
                    .isEqualTo(rejected.equals(expired) ? "EXPIRED" : "TEMP");
            assertThat(
                            jdbcTemplate.queryForObject(
                                    "select count(*) from sys.file_ref where file_id=?",
                                    Integer.class,
                                    rejected))
                    .isZero();
        }
        assertThat(
                        jdbcTemplate.queryForList(
                                "select r.file_id from sys.file_ref r join sys.org_person p on p.id=r.doc_id join sys.iam_user u on u.person_id=p.id where u.id=? and r.doc_type='ORG_PERSON' and r.category='SIGNATURE' and not r.removed and r.file_id=p.signature_sample_file_id",
                                UUID.class,
                                users.authorUserId()))
                .containsExactly(original);
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select count(*) from sys.aud_log where action='audit.signature-sample.replace' and operator_id=?",
                                Integer.class,
                                users.authorUserId()))
                .isOne();
    }

    private UUID damagedPng(Path dir, UUID uploader) throws Exception {
        // 模拟上传后损坏，使用独立测试卷，避免改写去重共享的图片。
        String volume = "INK_" + UUID.randomUUID().toString().substring(0, 8);
        Files.write(dir.resolve("broken.png"), new byte[] {1, 2, 3});
        jdbcTemplate.update(
                "insert into sys.file_volume(code,name,root_path,kind) values(?,?,?,'ONLINE')",
                volume,
                volume,
                dir.toString());
        UUID blob =
                jdbcTemplate.queryForObject(
                        "insert into sys.file_blob(sha256,size_bytes,mime_type,volume_code,rel_path) values(?,3,'image/png',?,'broken.png') returning id",
                        UUID.class,
                        UUID.randomUUID().toString().replace("-", "").repeat(2),
                        volume);
        return jdbcTemplate.queryForObject(
                "insert into sys.file_object(blob_id,category,original_name,uploader_id,status) values(?,'SIGNATURE','broken.png',?,'TEMP') returning id",
                UUID.class,
                blob,
                uploader);
    }

    private UUID upload(MockHttpSession session) throws Exception {
        return uploadPng(session, "SIGNATURE");
    }

    private UUID uploadPng(MockHttpSession session, String category) throws Exception {
        var bytes = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(32, 16, BufferedImage.TYPE_INT_ARGB), "png", bytes);
        return upload(
                session,
                category,
                new MockMultipartFile(
                        "file", "test-signature.png", "image/png", bytes.toByteArray()));
    }

    private UUID upload(MockHttpSession session, String category, MockMultipartFile file)
            throws Exception {
        var result =
                mockMvc.perform(
                                multipart("/api/v1/file/files")
                                        .file(file)
                                        .param("category", category)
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
