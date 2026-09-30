package com.plant.eam.ops.app;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.plant.eam.support.*;
import java.util.*;
import org.junit.jupiter.api.*;

@DemoIntegrationTest
class OpsFeedbackTest extends DemoScenarioSupport {
    @org.springframework.beans.factory.annotation.Autowired com.plant.eam.file.api.FileApi files;

    @Test
    @DisplayName("反馈截图真实私有文件：仅本人和当前处理权限者可读；撤权立即 404")
    void screenshotScopeUsesActualFileProvider() throws Exception {
        var users = createDemoUsers();
        var author = login(users.authorUsername(), users.authorPassword());
        var other = login(users.approverUsername(), users.approverPassword());
        var out = new java.io.ByteArrayOutputStream();
        javax.imageio.ImageIO.write(
                new java.awt.image.BufferedImage(2, 2, java.awt.image.BufferedImage.TYPE_INT_RGB),
                "png",
                out);
        java.util.UUID fileId;
        org.springframework.security.core.context.SecurityContextHolder.setContext(
                (org.springframework.security.core.context.SecurityContext)
                        author.getAttribute("SPRING_SECURITY_CONTEXT"));
        try {
            fileId =
                    files.upload(
                                    new org.springframework.mock.web.MockMultipartFile(
                                            "file",
                                            "controlled.png",
                                            "image/png",
                                            out.toByteArray()),
                                    "PHOTO")
                            .id();
        } finally {
            org.springframework.security.core.context.SecurityContextHolder.clearContext();
        }
        var response =
                mockMvc.perform(
                                post("/api/v1/ops/feedback")
                                        .session(author)
                                        .with(csrf())
                                        .contentType("application/json")
                                        .content(
                                                objectMapper.writeValueAsString(
                                                        Map.of(
                                                                "channel",
                                                                "WEB",
                                                                "description",
                                                                "受控截图反馈",
                                                                "screenshotFileId",
                                                                fileId))))
                        .andExpect(status().isCreated())
                        .andReturn()
                        .getResponse()
                        .getContentAsString();
        String id = objectMapper.readTree(response).path("id").asText();
        mockMvc.perform(get("/api/v1/file/files/" + fileId + "/content").session(author))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/ops/feedback/" + id).session(other))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/v1/file/files/" + fileId + "/content").session(other))
                .andExpect(status().isNotFound());
        grantUserPermission(users.approverUserId(), "ops:feedback:handle");
        jdbcTemplate.update("update sys.auth_version set version=version+1 where id=1");
        mockMvc.perform(get("/api/v1/file/files/" + fileId + "/content").session(other))
                .andExpect(status().isOk());
        jdbcTemplate.update(
                "delete from sys.auth_role_permission where permission_code=?",
                "ops:feedback:handle");
        jdbcTemplate.update("update sys.auth_version set version=version+1 where id=1");
        mockMvc.perform(get("/api/v1/file/files/" + fileId + "/content").session(other))
                .andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("问题反馈使用可信身份、路由脱敏、未知日志和自报终端拒绝；处理权限、版本和终态动作由服务器约束")
    void feedbackSafetyAndActions() throws Exception {
        var users = createDemoUsers();
        var session = login(users.authorUsername(), users.authorPassword());
        var submitted =
                mockMvc.perform(
                                post("/api/v1/ops/feedback")
                                        .session(session)
                                        .with(csrf())
                                        .contentType("application/json")
                                        .content(
                                                objectMapper.writeValueAsString(
                                                        Map.of(
                                                                "channel",
                                                                "WEB",
                                                                "route",
                                                                "/search?token=discard#fragment",
                                                                "description",
                                                                "受控反馈",
                                                                "clientLog",
                                                                List.of(
                                                                        Map.of(
                                                                                "at",
                                                                                "2026-09-30T12:00:00Z",
                                                                                "actionCode",
                                                                                "search.submit",
                                                                                "route",
                                                                                "/search?q=discard"))))))
                        .andExpect(status().isCreated())
                        .andReturn()
                        .getResponse()
                        .getContentAsString();
        var feedback = objectMapper.readTree(submitted);
        String id = feedback.path("id").asText();
        assertThat(feedback.path("userId").asText()).isEqualTo(users.authorUserId().toString());
        assertThat(feedback.path("route").asText()).isEqualTo("/search");
        assertThat(submitted).doesNotContain("discard", "fragment");
        mockMvc.perform(
                        post("/api/v1/ops/feedback")
                                .session(session)
                                .with(csrf())
                                .contentType("application/json")
                                .content(
                                        "{\"channel\":\"WEB\",\"description\":\"受控\",\"deviceId\":\""
                                                + UUID.randomUUID()
                                                + "\"}"))
                .andExpect(status().isUnprocessableEntity());
        mockMvc.perform(
                        post("/api/v1/ops/feedback")
                                .session(session)
                                .with(csrf())
                                .contentType("application/json")
                                .content(
                                        "{\"channel\":\"WEB\",\"description\":\"受控\",\"clientLog\":[{\"password\":\"controlled-forbidden\"}]}"))
                .andExpect(status().isUnprocessableEntity());
        mockMvc.perform(
                        post("/api/v1/ops/feedback/" + id + "/actions/accept")
                                .session(session)
                                .with(csrf())
                                .contentType("application/json")
                                .content("{\"version\":0}"))
                .andExpect(status().isForbidden());
        grantUserPermission(users.authorUserId(), "ops:feedback:handle");
        jdbcTemplate.update("update sys.auth_version set version=version+1 where id=1");
        mockMvc.perform(
                        post("/api/v1/ops/feedback/" + id + "/actions/accept")
                                .session(session)
                                .with(csrf())
                                .contentType("application/json")
                                .content("{\"version\":0}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACCEPTED"));
        mockMvc.perform(
                        post("/api/v1/ops/feedback/" + id + "/actions/resolve")
                                .session(session)
                                .with(csrf())
                                .contentType("application/json")
                                .content("{\"version\":0,\"resolution\":\"受控结论\"}"))
                .andExpect(status().isConflict());
        mockMvc.perform(
                        post("/api/v1/ops/feedback/" + id + "/actions/resolve")
                                .session(session)
                                .with(csrf())
                                .contentType("application/json")
                                .content("{\"version\":1,\"resolution\":\"受控结论\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.availableActions").isEmpty());
        mockMvc.perform(
                        post("/api/v1/ops/feedback/" + id + "/actions/reject")
                                .session(session)
                                .with(csrf())
                                .contentType("application/json")
                                .content("{\"version\":2,\"resolution\":\"受控结论\"}"))
                .andExpect(status().isConflict());
    }
}
