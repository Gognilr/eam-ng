package com.plant.eam.file.scenario;

import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.plant.eam.support.DemoIntegrationTest;
import com.plant.eam.support.DemoScenarioSupport.DemoUsers;
import com.plant.eam.support.file.FileScenarioSupport;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpSession;

@DemoIntegrationTest
class AC_FILE_001_ExecutableMasqueradeTest extends FileScenarioSupport {

    @Test
    @DisplayName("AC-FILE-001 上传伪装成 JPG 的可执行文件时拒绝保存")
    void executableContentCannotMasqueradeAsJpeg() throws Exception {
        DemoUsers users = createDemoUsers();
        MockHttpSession author = login(users.authorUsername(), users.authorPassword());
        byte[] executable = new byte[512];
        executable[0] = 'M';
        executable[1] = 'Z';
        executable[0x3c] = 0x40;
        executable[0x40] = 'P';
        executable[0x41] = 'E';
        executable[0x42] = 0;
        executable[0x43] = 0;

        mockMvc.perform(
                        org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                                .multipart("/api/v1/file/files")
                                .file(
                                        new org.springframework.mock.web.MockMultipartFile(
                                                "file", "invoice.jpg", "image/jpeg", executable))
                                .param("category", "PHOTO")
                                .session(author)
                                .with(
                                        org.springframework.security.test.web.servlet.request
                                                .SecurityMockMvcRequestPostProcessors.csrf()))
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(jsonPath("$.code").value("FILE-004"));
    }
}
