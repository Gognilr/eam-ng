package com.plant.eam.file.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.plant.eam.support.DemoIntegrationTest;
import com.plant.eam.support.DemoScenarioSupport.DemoUsers;
import com.plant.eam.support.file.FileScenarioSupport;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.OffsetDateTime;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MvcResult;

@DemoIntegrationTest
class AC_FILE_004_ArchiveKeepsThumbnailTest extends FileScenarioSupport {

    @Test
    @DisplayName("AC-FILE-004 年度结转删除在线原图但保留缩略图，归档卷离线时提示位置")
    void archiveRetainsOnlineThumbnailAndReportsOfflineLocation(@TempDir Path tempDir)
            throws Exception {
        DemoUsers users = createDemoUsers();
        MockHttpSession withoutStoragePermission =
                login(users.authorUsername(), users.authorPassword());
        mockMvc.perform(get("/api/v1/file/volumes").session(withoutStoragePermission))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.status").value(403));
        grantStoragePermissions(users);
        MockHttpSession author = login(users.authorUsername(), users.authorPassword());
        UUID fileId = attachPhoto(users, author, sampleJpeg());
        jdbcTemplate.update(
                "update sys.file_object set created_at = ? where id = ?",
                OffsetDateTime.parse("2025-06-15T10:00:00+08:00"),
                fileId);

        UUID blobId =
                jdbcTemplate.queryForObject(
                        "select blob_id from sys.file_object where id = ?", UUID.class, fileId);
        var before =
                jdbcTemplate.queryForMap(
                        "select v.root_path as root_path, b.volume_code as volume_code, b.rel_path as rel_path, b.thumb_rel_path as thumb_rel_path from sys.file_blob b join sys.file_volume v on v.code = b.volume_code where b.id = ?",
                        blobId);
        Path originalPath =
                Path.of((String) before.get("root_path")).resolve((String) before.get("rel_path"));
        Path thumbnailPath =
                Path.of((String) before.get("root_path"))
                        .resolve((String) before.get("thumb_rel_path"));
        assertThat(Files.exists(originalPath)).isTrue();
        assertThat(Files.exists(thumbnailPath)).isTrue();

        String archiveCode =
                "ARCH_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        Path archiveRoot = tempDir.resolve("archive");
        MvcResult volume =
                mockMvc.perform(
                                post("/api/v1/file/volumes")
                                        .session(author)
                                        .with(
                                                org.springframework.security.test.web.servlet
                                                        .request
                                                        .SecurityMockMvcRequestPostProcessors
                                                        .csrf())
                                        .contentType("application/json")
                                        .content(
                                                objectMapper.writeValueAsString(
                                                        Map.of(
                                                                "code",
                                                                archiveCode,
                                                                "name",
                                                                "归档测试卷",
                                                                "rootPath",
                                                                archiveRoot.toString(),
                                                                "kind",
                                                                "ARCHIVE",
                                                                "status",
                                                                "ONLINE"))))
                        .andExpect(status().isCreated())
                        .andReturn();
        var createdVolume = objectMapper.readTree(volume.getResponse().getContentAsString());
        assertThat(createdVolume.get("code").asString()).isEqualTo(archiveCode);
        assertThat(createdVolume.get("warnPercent").asInt()).isEqualTo(80);

        MvcResult job =
                mockMvc.perform(
                                post("/api/v1/file/archive-jobs")
                                        .session(author)
                                        .with(
                                                org.springframework.security.test.web.servlet
                                                        .request
                                                        .SecurityMockMvcRequestPostProcessors
                                                        .csrf())
                                        .contentType("application/json")
                                        .content(
                                                objectMapper.writeValueAsString(
                                                        Map.of(
                                                                "year",
                                                                2025,
                                                                "categories",
                                                                java.util.List.of("PHOTO"),
                                                                "targetVolumeCode",
                                                                archiveCode,
                                                                "deleteOnline",
                                                                true))))
                        .andExpect(status().isAccepted())
                        .andReturn();
        UUID jobId =
                UUID.fromString(
                        objectMapper
                                .readTree(job.getResponse().getContentAsString())
                                .get("id")
                                .asString());
        awaitArchiveCompletion(author, jobId);

        assertThat(Files.exists(originalPath)).isFalse();
        assertThat(Files.exists(thumbnailPath)).isTrue();
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select thumb_volume_code from sys.file_blob where id = ?",
                                String.class,
                                blobId))
                .isEqualTo(before.get("volume_code"));

        mockMvc.perform(
                        put("/api/v1/file/volumes/{code}", archiveCode)
                                .session(author)
                                .with(
                                        org.springframework.security.test.web.servlet.request
                                                .SecurityMockMvcRequestPostProcessors.csrf())
                                .contentType("application/json")
                                .content(
                                        objectMapper.writeValueAsString(
                                                Map.of("status", "OFFLINE"))))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/v1/file/files/{id}/thumbnail", fileId).session(author))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/file/files/{id}/content", fileId).session(author))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("FILE-ARCHIVED-OFFLINE"))
                .andExpect(
                        jsonPath("$.detail")
                                .value(org.hamcrest.Matchers.containsString(archiveCode)));
    }

    private void awaitArchiveCompletion(MockHttpSession session, UUID jobId) throws Exception {
        long deadline = System.nanoTime() + java.time.Duration.ofSeconds(30).toNanos();
        String status = "";
        while (System.nanoTime() < deadline) {
            MvcResult result =
                    mockMvc.perform(get("/api/v1/file/archive-jobs/{id}", jobId).session(session))
                            .andExpect(status().isOk())
                            .andReturn();
            status =
                    objectMapper
                            .readTree(result.getResponse().getContentAsString())
                            .get("status")
                            .asString();
            if ("DONE".equals(status) || "FAILED".equals(status)) {
                break;
            }
            Thread.sleep(100);
        }
        assertThat(status).isEqualTo("DONE");
    }
}
