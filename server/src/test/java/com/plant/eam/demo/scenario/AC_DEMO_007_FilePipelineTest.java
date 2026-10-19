package com.plant.eam.demo.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.plant.eam.support.DemoIntegrationTest;
import com.plant.eam.support.DemoScenarioSupport;
import com.plant.eam.support.DemoScenarioSupport.DemoUsers;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpSession;

@DemoIntegrationTest
class AC_DEMO_007_FilePipelineTest extends DemoScenarioSupport {

    @Test
    @DisplayName("AC-DEMO-007 照片按内容识别并生成缩略图且受单据范围保护")
    void photoUploadDetectsContentAndCreatesThumbnail() throws Exception {
        DemoUsers users = createDemoUsers();
        MockHttpSession author = login(users.authorUsername(), users.authorPassword());
        var docId = createRequest(users, author);
        var fileId = uploadAndAttachPhoto(users, author, docId);

        mockMvc.perform(get("/api/v1/file/files/{id}/content", fileId).session(author))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith("image/jpeg"));
        mockMvc.perform(get("/api/v1/file/files/{id}/thumbnail", fileId).session(author))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith("image/jpeg"));
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select b.mime_type from sys.file_blob b join sys.file_object o on o.blob_id = b.id where o.id = ?",
                                String.class,
                                fileId))
                .isEqualTo("image/jpeg");
    }
}
