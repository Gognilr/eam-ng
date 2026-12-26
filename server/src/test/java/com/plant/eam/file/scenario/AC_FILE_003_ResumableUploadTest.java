package com.plant.eam.file.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.plant.eam.iam.support.TerminalCertificateFixtures;
import com.plant.eam.iam.support.TerminalCertificateFixtures.Authority;
import com.plant.eam.support.DemoIntegrationTest;
import com.plant.eam.support.DemoScenarioSupport.DemoUsers;
import com.plant.eam.support.file.FileScenarioSupport;
import java.io.ByteArrayOutputStream;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MvcResult;

@DemoIntegrationTest
@TestPropertySource(
        properties = {
            "eam.security.trusted-proxies=127.0.0.1",
            "eam.security.enrollment-proxies=127.0.0.1",
            "eam.security.enrollment-base-url=https://eam.test.invalid/mobile"
        })
class AC_FILE_003_ResumableUploadTest extends FileScenarioSupport {

    private static final Authority TEST_CA = TerminalCertificateFixtures.newAuthority();

    @DynamicPropertySource
    static void certificateProperties(DynamicPropertyRegistry registry) {
        registry.add("eam.security.iam-root-ca-sha256", TEST_CA::rootFingerprint);
    }

    @Test
    @DisplayName("AC-FILE-003 分片上传中断后重连续传，重传幂等且原始 SHA-256 校验通过")
    void interruptedUploadResumesAndVerifiesRawSha256() throws Exception {
        DemoUsers users = createDemoUsers();
        grantDeviceAdministrationPermission(users);
        MockHttpSession author = login(users.authorUsername(), users.authorPassword());
        MobileSession mobile = registerAndLoginPersonalDevice(users, author);
        byte[] photo = largeJpeg();
        UUID fileId = UUID.randomUUID();
        String sha256 =
                HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(photo));
        Map<String, Object> request =
                Map.of(
                        "fileId",
                        fileId,
                        "category",
                        "PHOTO",
                        "originalName",
                        "weak-network.jpg",
                        "totalSize",
                        photo.length,
                        "expectedSha256",
                        sha256);
        var mobileRequest = new java.util.HashMap<>(request);
        UUID mobileFile = UUID.randomUUID();
        mobileRequest.put("fileId", mobileFile);
        mockMvc.perform(
                        post("/mapi/v1/file/uploads")
                                .with(trustedProxyRequest())
                                .header(
                                        "X-Client-Cert-Fingerprint",
                                        mobile.certificateFingerprint())
                                .header("Authorization", "Bearer " + mobile.accessToken())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(objectMapper.writeValueAsString(mobileRequest)))
                .andExpect(status().isOk());
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select device_id from sys.file_upload where file_id=?",
                                UUID.class,
                                mobileFile))
                .isEqualTo(mobile.deviceId());
        mockMvc.perform(
                        post("/api/v1/file/uploads/{fileId}/complete", mobileFile)
                                .session(author)
                                .with(
                                        org.springframework.security.test.web.servlet.request
                                                .SecurityMockMvcRequestPostProcessors.csrf()))
                .andExpect(status().isNotFound());
        mobileRequest.put("deviceId", UUID.randomUUID());
        mobileRequest.put("fileId", UUID.randomUUID());
        mockMvc.perform(
                        post("/mapi/v1/file/uploads")
                                .with(trustedProxyRequest())
                                .header(
                                        "X-Client-Cert-Fingerprint",
                                        mobile.certificateFingerprint())
                                .header("Authorization", "Bearer " + mobile.accessToken())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(objectMapper.writeValueAsString(mobileRequest)))
                .andExpect(status().isNotFound());
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select count(*) from sys.file_upload where file_id=?",
                                Integer.class,
                                mobileRequest.get("fileId")))
                .isZero();
        MvcResult initialized = initializeUpload(author, request);
        var initBody = objectMapper.readTree(initialized.getResponse().getContentAsString());
        int chunkSize = initBody.get("chunkSize").asInt();
        assertThat(photo.length).isGreaterThan(chunkSize);
        MvcResult mobileResume =
                mockMvc.perform(
                                post("/mapi/v1/file/uploads")
                                        .with(trustedProxyRequest())
                                        .header(
                                                "X-Client-Cert-Fingerprint",
                                                mobile.certificateFingerprint())
                                        .header("Authorization", "Bearer " + mobile.accessToken())
                                        .contentType(MediaType.APPLICATION_JSON)
                                        .content(objectMapper.writeValueAsString(request)))
                        .andExpect(status().isOk())
                        .andReturn();
        assertThat(
                        objectMapper
                                .readTree(mobileResume.getResponse().getContentAsString())
                                .get("fileId")
                                .asString())
                .isEqualTo(fileId.toString());

        MockHttpSession otherUser = login(users.approverUsername(), users.approverPassword());
        mockMvc.perform(
                        put("/api/v1/file/uploads/{fileId}/chunks/{n}", fileId, 0)
                                .session(otherUser)
                                .with(
                                        org.springframework.security.test.web.servlet.request
                                                .SecurityMockMvcRequestPostProcessors.csrf())
                                .contentType(MediaType.APPLICATION_OCTET_STREAM)
                                .content(Arrays.copyOfRange(photo, 0, chunkSize)))
                .andExpect(status().isNotFound());
        mockMvc.perform(
                        post("/api/v1/file/uploads/{fileId}/complete", fileId)
                                .session(otherUser)
                                .with(
                                        org.springframework.security.test.web.servlet.request
                                                .SecurityMockMvcRequestPostProcessors.csrf()))
                .andExpect(status().isNotFound());

        int chunkCount = (photo.length + chunkSize - 1) / chunkSize;
        uploadChunk(author, fileId, photo, chunkSize, 0);
        uploadChunk(author, fileId, photo, chunkSize, 0);

        MvcResult resumed = initializeUpload(author, request);
        var received =
                objectMapper.readTree(resumed.getResponse().getContentAsString()).get("received");
        assertThat(received.size()).isEqualTo(1);
        assertThat(received.get(0).asInt()).isZero();
        for (int index = 1; index < chunkCount; index++) {
            uploadChunk(author, fileId, photo, chunkSize, index);
        }

        MvcResult completed =
                mockMvc.perform(
                                post("/api/v1/file/uploads/{fileId}/complete", fileId)
                                        .session(author)
                                        .with(
                                                org.springframework.security.test.web.servlet
                                                        .request
                                                        .SecurityMockMvcRequestPostProcessors
                                                        .csrf()))
                        .andExpect(status().isOk())
                        .andReturn();
        assertThat(
                        UUID.fromString(
                                objectMapper
                                        .readTree(completed.getResponse().getContentAsString())
                                        .get("id")
                                        .asString()))
                .isEqualTo(fileId);
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select status from sys.file_upload where file_id = ?",
                                String.class,
                                fileId))
                .isEqualTo("COMPLETE");
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select status from sys.file_object where id = ?",
                                String.class,
                                fileId))
                .isEqualTo("TEMP");
    }

    private MvcResult initializeUpload(MockHttpSession session, Map<String, Object> request)
            throws Exception {
        return mockMvc.perform(
                        post("/api/v1/file/uploads")
                                .session(session)
                                .with(
                                        org.springframework.security.test.web.servlet.request
                                                .SecurityMockMvcRequestPostProcessors.csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isOk())
                .andReturn();
    }

    private void grantDeviceAdministrationPermission(DemoUsers users) {
        UUID roleId =
                jdbcTemplate.queryForObject(
                        "select pr.role_id from sys.iam_user u join sys.org_person_post pp on pp.person_id = u.person_id and pp.primary_post = true join sys.auth_post_role pr on pr.post_id = pp.post_id where u.id = ?",
                        UUID.class,
                        users.authorUserId());
        jdbcTemplate.update(
                "insert into sys.auth_role_permission (role_id, permission_code) values (?, 'ops:device:manage') on conflict do nothing",
                roleId);
    }

    private MobileSession registerAndLoginPersonalDevice(DemoUsers users, MockHttpSession author)
            throws Exception {
        mockMvc.perform(
                        put("/api/v1/iam/ca/active")
                                .session(author)
                                .with(
                                        org.springframework.security.test.web.servlet.request
                                                .SecurityMockMvcRequestPostProcessors.csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(
                                        objectMapper.writeValueAsString(
                                                Map.of(
                                                        "name",
                                                        "file scenario CA",
                                                        "certificatePem",
                                                        TEST_CA.intermediateCertificatePem(),
                                                        "chainPem",
                                                        TEST_CA.rootCertificatePem(),
                                                        "pkcs8PrivateKeyPem",
                                                        TEST_CA.intermediatePrivateKeyPem(),
                                                        "currentPassword",
                                                        users.authorPassword()))))
                .andExpect(status().is2xxSuccessful());

        MvcResult registered =
                mockMvc.perform(
                                post("/api/v1/iam/devices")
                                        .session(author)
                                        .with(
                                                org.springframework.security.test.web.servlet
                                                        .request
                                                        .SecurityMockMvcRequestPostProcessors
                                                        .csrf())
                                        .contentType(MediaType.APPLICATION_JSON)
                                        .content(
                                                objectMapper.writeValueAsString(
                                                        Map.of(
                                                                "deviceNo",
                                                                "FILE-"
                                                                        + UUID.randomUUID()
                                                                                .toString()
                                                                                .substring(0, 8),
                                                                "name",
                                                                "file scenario phone",
                                                                "deviceKind",
                                                                "EX_PHONE",
                                                                "mode",
                                                                "PERSONAL",
                                                                "ownerUserId",
                                                                users.authorUserId(),
                                                                "model",
                                                                "scenario-model",
                                                                "androidVersion",
                                                                "15",
                                                                "nfcSupported",
                                                                false,
                                                                "remark",
                                                                "scenario terminal"))))
                        .andExpect(status().isCreated())
                        .andReturn();
        var device = objectMapper.readTree(registered.getResponse().getContentAsString());
        UUID deviceId = UUID.fromString(device.get("id").asString());

        MvcResult codeResult =
                mockMvc.perform(
                                post("/api/v1/iam/devices/{id}/actions/enroll-code", deviceId)
                                        .session(author)
                                        .with(
                                                org.springframework.security.test.web.servlet
                                                        .request
                                                        .SecurityMockMvcRequestPostProcessors
                                                        .csrf())
                                        .contentType(MediaType.APPLICATION_JSON)
                                        .content("{\"version\":0}"))
                        .andExpect(status().isOk())
                        .andReturn();
        String payload =
                objectMapper
                        .readTree(codeResult.getResponse().getContentAsString())
                        .get("payload")
                        .asString();
        String enrollCode = payload.substring(payload.lastIndexOf(':') + 1);
        String csr = TerminalCertificateFixtures.csr(TerminalCertificateFixtures.keyPair());

        MvcResult enrolled =
                mockMvc.perform(
                                post("/mapi/v1/iam/devices/enroll")
                                        .with(trustedProxyRequest())
                                        .contentType(MediaType.APPLICATION_JSON)
                                        .content(
                                                objectMapper.writeValueAsString(
                                                        Map.of(
                                                                "enrollCode",
                                                                enrollCode,
                                                                "csrPem",
                                                                csr,
                                                                "model",
                                                                "scenario-model",
                                                                "androidVersion",
                                                                "15",
                                                                "nfcSupported",
                                                                false))))
                        .andExpect(status().is2xxSuccessful())
                        .andReturn();
        String fingerprint =
                objectMapper
                        .readTree(enrolled.getResponse().getContentAsString())
                        .get("fingerprint")
                        .asString();

        MvcResult login =
                mockMvc.perform(
                                post("/mapi/v1/iam/auth/login")
                                        .with(trustedProxyRequest())
                                        .header("X-Client-Cert-Fingerprint", fingerprint)
                                        .contentType(MediaType.APPLICATION_JSON)
                                        .content(
                                                objectMapper.writeValueAsString(
                                                        Map.of(
                                                                "username",
                                                                users.authorUsername(),
                                                                "password",
                                                                users.authorPassword()))))
                        .andExpect(status().isOk())
                        .andReturn();
        String accessToken =
                objectMapper
                        .readTree(login.getResponse().getContentAsString())
                        .get("accessToken")
                        .asString();
        return new MobileSession(fingerprint, accessToken, deviceId);
    }

    private static org.springframework.test.web.servlet.request.RequestPostProcessor
            trustedProxyRequest() {
        return request -> {
            request.setRemoteAddr("127.0.0.1");
            return request;
        };
    }

    private record MobileSession(
            String certificateFingerprint, String accessToken, UUID deviceId) {}

    private void uploadChunk(
            MockHttpSession session, UUID fileId, byte[] content, int chunkSize, int index)
            throws Exception {
        int start = index * chunkSize;
        int end = Math.min(start + chunkSize, content.length);
        mockMvc.perform(
                        put("/api/v1/file/uploads/{fileId}/chunks/{n}", fileId, index)
                                .session(session)
                                .with(
                                        org.springframework.security.test.web.servlet.request
                                                .SecurityMockMvcRequestPostProcessors.csrf())
                                .contentType(MediaType.APPLICATION_OCTET_STREAM)
                                .content(Arrays.copyOfRange(content, start, end)))
                .andExpect(status().isNoContent());
    }

    private static byte[] largeJpeg() throws Exception {
        java.awt.image.BufferedImage image =
                new java.awt.image.BufferedImage(
                        1800, 1800, java.awt.image.BufferedImage.TYPE_INT_RGB);
        Random random = new Random(1024L);
        for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < image.getWidth(); x++) {
                image.setRGB(x, y, random.nextInt(0x1000000));
            }
        }
        try (ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            javax.imageio.ImageIO.write(image, "jpg", output);
            return output.toByteArray();
        }
    }
}
