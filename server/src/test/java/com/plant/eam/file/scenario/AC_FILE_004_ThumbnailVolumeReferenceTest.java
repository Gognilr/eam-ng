package com.plant.eam.file.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.plant.eam.support.DemoIntegrationTest;
import com.plant.eam.support.file.FileScenarioSupport;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.ResultActions;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@DemoIntegrationTest
class AC_FILE_004_ThumbnailVolumeReferenceTest extends FileScenarioSupport {

    @Test
    @DisplayName("AC-FILE-004 仅承载归档缩略图的卷仍禁止改路径和卷类型，但允许改卷名称")
    void thumbnailOnlyVolumeRemainsReferenced(@TempDir Path dir) throws Exception {
        var users = createDemoUsers();
        grantStoragePermissions(users);
        var session = login(users.authorUsername(), users.authorPassword());
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        String online = "THUMB_" + suffix;
        String archive = "ARCH_" + suffix;
        var root = Files.createDirectory(dir.resolve("online"));
        var target = Files.createDirectory(dir.resolve("archive"));
        for (var code : new String[] {online, archive}) {
            jdbcTemplate.update(
                    "insert into sys.file_volume(code,name,root_path,kind) values(?,?,?,?)",
                    code,
                    code,
                    code.equals(online) ? root.toString() : target.toString(),
                    code.equals(online) ? "ONLINE" : "ARCHIVE");
        }
        var content = sampleJpeg();
        Files.write(root.resolve("thumb.jpg"), content);
        jdbcTemplate.update(
                "insert into sys.file_blob(sha256,size_bytes,mime_type,volume_code,rel_path,thumb_volume_code,thumb_rel_path,status) values(?,?,'image/jpeg',?,'photo.jpg',?,'thumb.jpg','ARCHIVED')",
                UUID.randomUUID().toString().replace("-", "").repeat(2),
                content.length,
                archive,
                online);
        for (var change :
                List.of(
                        Map.of("rootPath", dir.resolve("other").toString()),
                        Map.of("kind", "ARCHIVE"))) {
            edit(session, online, change)
                    .andExpect(status().isUnprocessableEntity())
                    .andExpect(jsonPath("$.code").value("FILE-022"));
        }
        edit(session, online, Map.of("name", "在线缩略图卷"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rootPath").value(root.toString()))
                .andExpect(jsonPath("$.kind").value("ONLINE"))
                .andExpect(jsonPath("$.name").value("在线缩略图卷"));
        assertThat(Files.readAllBytes(root.resolve("thumb.jpg"))).containsExactly(content);
    }

    private ResultActions edit(MockHttpSession session, String code, Map<String, String> change)
            throws Exception {
        return mockMvc.perform(
                put("/api/v1/file/volumes/{code}", code)
                        .session(session)
                        .with(csrf())
                        .contentType("application/json")
                        .content(objectMapper.writeValueAsBytes(change)));
    }
}
