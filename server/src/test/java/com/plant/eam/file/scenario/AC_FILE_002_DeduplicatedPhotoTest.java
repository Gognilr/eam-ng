package com.plant.eam.file.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.plant.eam.support.DemoIntegrationTest;
import com.plant.eam.support.DemoScenarioSupport.DemoUsers;
import com.plant.eam.support.file.FileScenarioSupport;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MvcResult;

@DemoIntegrationTest
class AC_FILE_002_DeduplicatedPhotoTest extends FileScenarioSupport {

    @Test
    @DisplayName("AC-FILE-002 相同照片保留两份文件元数据但只存一份内容，并支持 Range")
    void duplicatePhotoReusesBlobAndSupportsRangeRead() throws Exception {
        DemoUsers users = createDemoUsers();
        MockHttpSession author = login(users.authorUsername(), users.authorPassword());
        byte[] photo = sampleJpeg();
        UUID first = attachPhoto(users, author, photo);
        UUID second = attachPhoto(users, author, photo);

        UUID firstBlob =
                jdbcTemplate.queryForObject(
                        "select blob_id from sys.file_object where id = ?", UUID.class, first);
        UUID secondBlob =
                jdbcTemplate.queryForObject(
                        "select blob_id from sys.file_object where id = ?", UUID.class, second);
        assertThat(secondBlob).isEqualTo(firstBlob);
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select count(*) from sys.file_object where blob_id = ?",
                                Integer.class,
                                firstBlob))
                .isEqualTo(2);

        MvcResult range =
                mockMvc.perform(
                                get("/api/v1/file/files/{id}/content", first)
                                        .session(author)
                                        .header("Range", "bytes=0-9"))
                        .andExpect(status().isPartialContent())
                        .andExpect(
                                header().string(
                                                "Content-Range",
                                                org.hamcrest.Matchers.startsWith("bytes 0-9/")))
                        .andReturn();
        assertThat(range.getResponse().getContentAsByteArray()).hasSize(10);

        mockMvc.perform(
                        get("/api/v1/file/files/{id}/content", first)
                                .session(author)
                                .header("Range", "bytes=999999-"))
                .andExpect(status().isRequestedRangeNotSatisfiable())
                .andExpect(jsonPath("$.code").value("FILE-025"));
    }
}
