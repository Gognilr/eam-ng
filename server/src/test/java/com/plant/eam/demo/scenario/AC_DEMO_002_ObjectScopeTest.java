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
class AC_DEMO_002_ObjectScopeTest extends DemoScenarioSupport {

    @Test
    @DisplayName("AC-DEMO-002 范围外申请人不能按编号读取单据或附件")
    void userOutsideOwnerOrganizationGetsNotFound() throws Exception {
        DemoUsers users = createDemoUsers();
        MockHttpSession author = login(users.authorUsername(), users.authorPassword());
        var docId = createRequest(users, author);
        var fileId = uploadAndAttachPhoto(users, author, docId);
        MockHttpSession approver = login(users.approverUsername(), users.approverPassword());

        mockMvc.perform(get("/api/v1/demo/requests").session(author))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[*].id", hasItem(docId.toString())));
        mockMvc.perform(get("/api/v1/demo/requests").session(approver))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[*].id", not(hasItem(docId.toString()))));
        mockMvc.perform(get("/api/v1/demo/requests/{id}", docId).session(approver))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/v1/file/files/{id}/content", fileId).session(approver))
                .andExpect(status().isNotFound());
    }
}
