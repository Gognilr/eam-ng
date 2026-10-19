package com.plant.eam.demo.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.plant.eam.support.DemoIntegrationTest;
import com.plant.eam.support.DemoScenarioSupport;
import com.plant.eam.support.DemoScenarioSupport.DemoUsers;
import java.time.Duration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpSession;

@DemoIntegrationTest
class AC_DEMO_006_ApprovalCompletionTest extends DemoScenarioSupport {

    @Test
    @DisplayName("AC-DEMO-006 审批通过推进状态并保留生命周期日志")
    void approvalCompletionAdvancesDocumentState() throws Exception {
        DemoUsers users = createDemoUsers();
        MockHttpSession author = login(users.authorUsername(), users.authorPassword());
        MockHttpSession approver = login(users.approverUsername(), users.approverPassword());
        var docId = createRequest(users, author);
        submit(author, docId);
        var taskId = pendingTaskId(users.approverUserId());

        approve(approver, taskId);
        await().atMost(Duration.ofSeconds(5))
                .untilAsserted(
                        () ->
                                assertThat(
                                                jdbcTemplate.queryForObject(
                                                        "select status from demo.demo_request where id = ?",
                                                        String.class,
                                                        docId))
                                        .isEqualTo("APPROVED"));

        mockMvc.perform(get("/api/v1/demo/requests/{id}", docId).session(author))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("APPROVED"))
                .andExpect(jsonPath("$.availableActions").isEmpty());
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select count(*) from sys.lc_state_log where doc_type = 'DEMO_REQ' and doc_id = ?",
                                Integer.class,
                                docId))
                .isEqualTo(3);
    }
}
