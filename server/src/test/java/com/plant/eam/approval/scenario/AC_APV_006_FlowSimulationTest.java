package com.plant.eam.approval.scenario;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.plant.eam.support.DemoIntegrationTest;
import com.plant.eam.support.DemoScenarioSupport;
import com.plant.eam.support.DemoScenarioSupport.DemoUsers;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpSession;

@DemoIntegrationTest
class AC_APV_006_FlowSimulationTest extends DemoScenarioSupport {

    @Test
    @DisplayName("AC-APV-006 按已登记单据事实试算审批节点并解析审批人")
    void simulationReturnsPathAndResolvedApproverForRegisteredDocumentFacts() throws Exception {
        DemoUsers users = createDemoUsers();
        grantUserPermission(users.approverUserId(), "sys:flow:edit");
        MockHttpSession flowEditor = login(users.approverUsername(), users.approverPassword());

        mockMvc.perform(
                        post(
                                        "/api/v1/approval/flows/{flowCode}/actions/simulate",
                                        "DEMO_SINGLE_APPROVAL")
                                .session(flowEditor)
                                .with(
                                        org.springframework.security.test.web.servlet.request
                                                .SecurityMockMvcRequestPostProcessors.csrf())
                                .contentType("application/json")
                                .content(
                                        objectMapper.writeValueAsString(
                                                Map.of(
                                                        "docType",
                                                        "DEMO_REQ",
                                                        "applicantUserId",
                                                        users.authorUserId(),
                                                        "facts",
                                                        Map.of(
                                                                "title",
                                                                "試算用示例单据",
                                                                "ownerOrgId",
                                                                users.authorOrgId(),
                                                                "applicantOrgId",
                                                                users.authorOrgId(),
                                                                "applicantUserId",
                                                                users.authorUserId().toString(),
                                                                "approverUserId",
                                                                users.approverUserId()
                                                                        .toString())))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.flowCode").value("DEMO_SINGLE_APPROVAL"))
                .andExpect(jsonPath("$.nodes.length()").value(1))
                .andExpect(jsonPath("$.nodes[0].nodeCode").value("review"))
                .andExpect(jsonPath("$.nodes[0].nextNodeCode").value("end"))
                .andExpect(
                        jsonPath("$.nodes[0].approvers[0].id")
                                .value(users.approverUserId().toString()))
                .andExpect(jsonPath("$.nodes[0].nodeFallbackUsed").value(false));
    }
}
