package com.plant.eam.demo.scenario;

import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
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
class AC_DEMO_003_AvailableActionsTest extends DemoScenarioSupport {

    @Test
    @DisplayName("AC-DEMO-003 详情动作由服务端按权限和状态返回")
    void availableActionsFollowPermissionAndStatus() throws Exception {
        DemoUsers users = createDemoUsers();
        MockHttpSession author = login(users.authorUsername(), users.authorPassword());
        var docId = createRequest(users, author);

        mockMvc.perform(get("/api/v1/demo/requests/{id}", docId).session(author))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.availableActions[*].code", hasItem("submit")));

        submit(author, docId);
        mockMvc.perform(get("/api/v1/demo/requests/{id}", docId).session(author))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.availableActions[*].code", not(hasItem("submit"))));
    }
}
