package com.plant.eam.file.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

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
import org.springframework.test.web.servlet.MvcResult;

@DemoIntegrationTest
class AC_FILE_003_ResumableUploadTest extends FileScenarioSupport {

    @Test
    @DisplayName("AC-FILE-003 分片上传中断后重连续传，重传幂等且原始 SHA-256 校验通过")
    void interruptedUploadResumesAndVerifiesRawSha256() throws Exception {
        DemoUsers users = createDemoUsers();
        MockHttpSession author = login(users.authorUsername(), users.authorPassword());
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
        MvcResult initialized = initializeUpload(author, request);
        var initBody = objectMapper.readTree(initialized.getResponse().getContentAsString());
        int chunkSize = initBody.get("chunkSize").asInt();
        assertThat(photo.length).isGreaterThan(chunkSize);
        MvcResult mobileResume =
                mockMvc.perform(
                                post("/mapi/v1/file/uploads")
                                        .session(author)
                                        .with(
                                                org.springframework.security.test.web.servlet
                                                        .request
                                                        .SecurityMockMvcRequestPostProcessors
                                                        .csrf())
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
