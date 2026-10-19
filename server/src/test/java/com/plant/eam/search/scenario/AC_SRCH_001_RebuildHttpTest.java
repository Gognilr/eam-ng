package com.plant.eam.search.scenario;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.plant.eam.support.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

@DemoIntegrationTest
class AC_SRCH_001_RebuildHttpTest extends DemoScenarioSupport {
    @MockitoBean(name = "applicationTaskExecutor")
    AsyncTaskExecutor executor;

    @Test
    @DisplayName("AC-SRCH-001 重建 HTTP 202 持久任务及真实异步认证上下文；排队后撤权拒绝，不伪造业务索引")
    void rebuildRechecksQueuedActorAndExposesCompletion() throws Exception {
        var users = createDemoUsers();
        var session = login(users.authorUsername(), users.authorPassword());
        mockMvc.perform(post("/api/v1/search/admin/rebuild").session(session).with(csrf()))
                .andExpect(status().isForbidden());
        grantUserPermission(users.authorUserId(), "sys:search:admin");
        jdbcTemplate.update("update sys.auth_version set version=version+1 where id=1");
        var pending = new ArrayList<Runnable>();
        doAnswer(
                        invocation -> {
                            pending.add(invocation.getArgument(0));
                            return null;
                        })
                .when(executor)
                .execute(any(Runnable.class));
        var result =
                mockMvc.perform(post("/api/v1/search/admin/rebuild").session(session).with(csrf()))
                        .andExpect(status().isAccepted())
                        .andExpect(jsonPath("$.status").value("RUNNING"))
                        .andReturn()
                        .getResponse()
                        .getContentAsString();
        String id = objectMapper.readTree(result).path("id").asText();
        assertThat(pending).hasSize(1);
        jdbcTemplate.update(
                "delete from sys.auth_role_permission where permission_code=?", "sys:search:admin");
        jdbcTemplate.update("update sys.auth_version set version=version+1 where id=1");
        pending.removeFirst().run();
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select status from sys.srch_rebuild_job where id=?",
                                String.class,
                                UUID.fromString(id)))
                .isEqualTo("FAILED");
        mockMvc.perform(get("/api/v1/search/admin/rebuilds/" + id).session(session))
                .andExpect(status().isForbidden());
        grantUserPermission(users.authorUserId(), "sys:search:admin");
        jdbcTemplate.update("update sys.auth_version set version=version+1 where id=1");
        var next =
                mockMvc.perform(post("/api/v1/search/admin/rebuild").session(session).with(csrf()))
                        .andExpect(status().isAccepted())
                        .andReturn()
                        .getResponse()
                        .getContentAsString();
        pending.removeFirst().run();
        mockMvc.perform(
                        get("/api/v1/search/admin/rebuilds/"
                                        + objectMapper.readTree(next).path("id").asText())
                                .session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DONE"))
                .andExpect(jsonPath("$.indexedCount").value(0));
        mockMvc.perform(get("/api/v1/search").param("q", "机械密封").session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(0));
    }
}
