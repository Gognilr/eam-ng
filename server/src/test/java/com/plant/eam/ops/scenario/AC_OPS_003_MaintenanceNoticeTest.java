package com.plant.eam.ops.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.plant.eam.support.DemoIntegrationTest;
import com.plant.eam.support.DemoScenarioSupport;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;

@DemoIntegrationTest
class AC_OPS_003_MaintenanceNoticeTest extends DemoScenarioSupport {

    @Test
    @DisplayName("AC-OPS-003 维护公告的认证读取、参数化等待、取消权限与历史保留")
    void noticeIsVisibleToAuthenticatedUsersAndRetainedAfterCancellation() throws Exception {
        var users = createDemoUsers();
        grantUserPermission(users.authorUserId(), "ops:maintenance:manage");
        grantUserPermission(users.approverUserId(), "ops:health:view");
        var author = login(users.authorUsername(), users.authorPassword());
        var reader = login(users.approverUsername(), users.approverPassword());

        mockMvc.perform(get("/api/v1/ops/maintenance-notices/current"))
                .andExpect(status().isUnauthorized());

        var empty =
                mockMvc.perform(get("/api/v1/ops/maintenance-notices/current").session(reader))
                        .andExpect(status().isOk())
                        .andReturn();
        assertThat(
                        objectMapper
                                .readTree(empty.getResponse().getContentAsString())
                                .path("current")
                                .isNull())
                .isTrue();

        var denied =
                mockMvc.perform(
                                post("/api/v1/ops/maintenance-notices")
                                        .session(reader)
                                        .with(csrf())
                                        .contentType(MediaType.APPLICATION_JSON)
                                        .content(noticeRequest("权限拒绝公告")))
                        .andExpect(status().isForbidden())
                        .andReturn();
        assertThat(denied.getResponse().getContentAsString()).doesNotContain("权限拒绝公告");

        var created =
                mockMvc.perform(
                                post("/api/v1/ops/maintenance-notices")
                                        .session(author)
                                        .with(csrf())
                                        .contentType(MediaType.APPLICATION_JSON)
                                        .content(noticeRequest("维护公告跨组织可见")))
                        .andExpect(status().isCreated())
                        .andExpect(jsonPath("$.waitMinutes").value(10))
                        .andExpect(jsonPath("$.notice.version").value(0))
                        .andReturn();
        UUID id =
                UUID.fromString(
                        objectMapper
                                .readTree(created.getResponse().getContentAsString())
                                .path("notice")
                                .path("id")
                                .asString());

        mockMvc.perform(get("/api/v1/ops/maintenance-notices/current").session(reader))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.current.id").value(id.toString()))
                .andExpect(jsonPath("$.current.title").value("维护公告跨组织可见"));

        mockMvc.perform(
                        post("/api/v1/ops/maintenance-notices/{id}/actions/start", id)
                                .session(author)
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(objectMapper.writeValueAsString(Map.of("version", 0))))
                .andExpect(status().isConflict());

        mockMvc.perform(
                        post("/api/v1/ops/maintenance-notices/{id}/actions/cancel", id)
                                .session(reader)
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(objectMapper.writeValueAsString(Map.of("version", 0))))
                .andExpect(status().isForbidden());

        mockMvc.perform(
                        post("/api/v1/ops/maintenance-notices/{id}/actions/cancel", id)
                                .session(author)
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(objectMapper.writeValueAsString(Map.of("version", 1))))
                .andExpect(status().isConflict());

        mockMvc.perform(
                        post("/api/v1/ops/maintenance-notices/{id}/actions/cancel", id)
                                .session(author)
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(objectMapper.writeValueAsString(Map.of("version", 0))))
                .andExpect(status().isOk());

        mockMvc.perform(
                        post("/api/v1/ops/maintenance-notices/{id}/actions/cancel", id)
                                .session(author)
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(objectMapper.writeValueAsString(Map.of("version", 0))))
                .andExpect(status().isConflict());

        mockMvc.perform(get("/api/v1/ops/maintenance-notices/current").session(reader))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.current").value(org.hamcrest.Matchers.nullValue()));

        assertThat(
                        jdbcTemplate.queryForObject(
                                "select status from sys.ops_maintenance_notice where id=?",
                                String.class,
                                id))
                .isEqualTo("CANCELLED");
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select count(*) from sys.ops_maintenance_notice where id=?",
                                Integer.class,
                                id))
                .isEqualTo(1);
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select count(*) from sys.aud_log where module_code='ops' and action like 'ops.maintenance.%'",
                                Integer.class))
                .isEqualTo(2);
    }

    private String noticeRequest(String title) throws Exception {
        return objectMapper.writeValueAsString(
                Map.of(
                        "title",
                        title,
                        "plannedStartAt",
                        clock.instant().plus(Duration.ofMinutes(15)).toString(),
                        "expectedEndAt",
                        clock.instant().plus(Duration.ofMinutes(45)).toString(),
                        "expectedImpact",
                        "系统短时只读，升级后恢复。",
                        "securityNote",
                        "请勿重复提交，恢复后重新登录。"));
    }
}
