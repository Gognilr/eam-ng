package com.plant.eam.support.file;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.plant.eam.support.DemoScenarioSupport;
import com.plant.eam.support.DemoScenarioSupport.DemoUsers;
import java.util.UUID;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MvcResult;

public abstract class FileScenarioSupport extends DemoScenarioSupport {

    protected MvcResult uploadPhoto(MockHttpSession session, String name, byte[] bytes)
            throws Exception {
        return mockMvc.perform(
                        multipart("/api/v1/file/files")
                                .file(new MockMultipartFile("file", name, null, bytes))
                                .param("category", "PHOTO")
                                .session(session)
                                .with(csrf()))
                .andReturn();
    }

    protected UUID attachPhoto(DemoUsers users, MockHttpSession session, byte[] bytes)
            throws Exception {
        UUID documentId = createRequest(users, session);
        MvcResult uploaded = uploadPhoto(session, "scenario-photo.jpg", bytes);
        UUID fileId =
                UUID.fromString(
                        objectMapper
                                .readTree(uploaded.getResponse().getContentAsString())
                                .get("id")
                                .asString());
        mockMvc.perform(
                        post("/api/v1/demo/requests/{id}/actions/attachments", documentId)
                                .session(session)
                                .with(csrf())
                                .contentType("application/json")
                                .content(
                                        objectMapper.writeValueAsString(
                                                java.util.Map.of(
                                                        "fileId", fileId, "category", "PHOTO"))))
                .andReturn();
        return fileId;
    }

    protected void grantStoragePermissions(DemoUsers users) {
        UUID roleId =
                jdbcTemplate.queryForObject(
                        "select pr.role_id from sys.iam_user u join sys.org_person_post pp on pp.person_id = u.person_id and pp.primary_post = true join sys.auth_post_role pr on pr.post_id = pp.post_id where u.id = ?",
                        UUID.class,
                        users.authorUserId());
        jdbcTemplate.update(
                "insert into sys.auth_role_permission (role_id, permission_code) values (?, 'ops:storage:manage'), (?, 'ops:storage:view') on conflict do nothing",
                roleId,
                roleId);
    }
}
