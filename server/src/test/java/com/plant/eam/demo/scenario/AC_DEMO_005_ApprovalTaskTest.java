package com.plant.eam.demo.scenario;

import static org.hamcrest.Matchers.hasItem;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.plant.eam.support.DemoIntegrationTest;
import com.plant.eam.support.DemoScenarioSupport;
import com.plant.eam.support.DemoScenarioSupport.DemoUsers;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpSession;

@DemoIntegrationTest
class AC_DEMO_005_ApprovalTaskTest extends DemoScenarioSupport {

    @Test
    @DisplayName("AC-DEMO-005 提交后通过审批 API 创建受理人的待办")
    void submissionCreatesApprovalTodoForConfiguredApprover() throws Exception {
        DemoUsers users = createDemoUsers();
        MockHttpSession author = login(users.authorUsername(), users.authorPassword());
        MockHttpSession approver = login(users.approverUsername(), users.approverPassword());
        var docId = createRequest(users, author);

        submit(author, docId);

        mockMvc.perform(get("/api/v1/approval/todo").session(approver))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[*].docId", hasItem(docId.toString())));
    }
}
