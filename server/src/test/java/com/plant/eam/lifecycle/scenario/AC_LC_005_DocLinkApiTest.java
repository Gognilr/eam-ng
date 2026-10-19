package com.plant.eam.lifecycle.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.plant.eam.support.DemoIntegrationTest;
import com.plant.eam.support.DemoScenarioSupport;
import com.plant.eam.support.DemoScenarioSupport.DemoUsers;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpSession;

@DemoIntegrationTest
class AC_LC_005_DocLinkApiTest extends DemoScenarioSupport {

    @Test
    @DisplayName("AC-LC-005 单据关联接口按两端范围过滤并保留解除历史")
    void documentLinksRespectScopeAndKeepRemovalHistory() throws Exception {
        DemoUsers users = createDemoUsers();
        grantLinkRemoval(users.authorUserId());
        MockHttpSession author = login(users.authorUsername(), users.authorPassword());
        MockHttpSession approver = login(users.approverUsername(), users.approverPassword());
        UUID fromId = createRequest(users, author);
        UUID toId = createRequest(users, author);

        mockMvc.perform(
                        post("/api/v1/lifecycle/links")
                                .session(author)
                                .with(csrf())
                                .contentType("application/json")
                                .content(
                                        objectMapper.writeValueAsString(
                                                new LinkRequest(
                                                        "DEMO_REQ",
                                                        fromId,
                                                        "DEMO_REQ",
                                                        toId,
                                                        "RELATED"))))
                .andExpect(status().isCreated());

        mockMvc.perform(
                        get("/api/v1/lifecycle/links")
                                .session(author)
                                .param("docType", "DEMO_REQ")
                                .param("docId", fromId.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].summary.title").isNotEmpty());

        mockMvc.perform(
                        get("/api/v1/lifecycle/state-logs")
                                .session(author)
                                .param("docType", "DEMO_REQ")
                                .param("docId", fromId.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1));

        mockMvc.perform(
                        get("/api/v1/lifecycle/links")
                                .session(approver)
                                .param("docType", "DEMO_REQ")
                                .param("docId", fromId.toString()))
                .andExpect(status().isNotFound());

        UUID linkId =
                jdbcTemplate.queryForObject(
                        "select id from sys.lc_doc_link where from_id = ? and to_id = ?",
                        UUID.class,
                        fromId,
                        toId);
        mockMvc.perform(
                        post("/api/v1/lifecycle/links/{id}/actions/remove", linkId)
                                .session(author)
                                .with(csrf())
                                .contentType("application/json")
                                .content(
                                        objectMapper.writeValueAsString(new RemoveRequest("重复关联"))))
                .andExpect(status().isNoContent());

        assertThat(
                        jdbcTemplate.queryForObject(
                                "select count(*) from sys.lc_doc_link where id = ?",
                                Integer.class,
                                linkId))
                .isZero();
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select reason from sys.lc_doc_link_removed where id = ?",
                                String.class,
                                linkId))
                .isEqualTo("重复关联");
    }

    private void grantLinkRemoval(UUID authorUserId) {
        UUID roleId =
                jdbcTemplate.queryForObject(
                        """
                                select r.id
                                from sys.auth_role r
                                join sys.auth_post_role pr on pr.role_id = r.id
                                join sys.org_post p on p.id = pr.post_id
                                join sys.org_person_post pp on pp.post_id = p.id
                                join sys.iam_user u on u.person_id = pp.person_id
                                where u.id = ? and r.code like 'ROLE_A_%'
                                """,
                        UUID.class, authorUserId);
        jdbcTemplate.update(
                "insert into sys.auth_role_permission (role_id, permission_code) values (?, 'sys:link:remove')",
                roleId);
    }

    private record LinkRequest(
            String fromType, UUID fromId, String toType, UUID toId, String linkType) {}

    private record RemoveRequest(String reason) {}
}
