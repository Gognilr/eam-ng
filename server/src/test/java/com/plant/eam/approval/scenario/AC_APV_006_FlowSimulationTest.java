package com.plant.eam.approval.scenario;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.plant.eam.support.DemoIntegrationTest;
import com.plant.eam.support.DemoScenarioSupport;
import com.plant.eam.support.DemoScenarioSupport.DemoUsers;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpSession;
import tools.jackson.databind.node.ObjectNode;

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
                                .with(csrf())
                                .contentType("application/json")
                                .content(simulationRequest(users)))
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

    @Test
    @DisplayName("AC-APV-006 实际保存的草稿可带并发版本回读、列出并试算，无须发布")
    void savedDraftCanBeReadListedAndSimulatedWithoutPublishing() throws Exception {
        DemoUsers users = createDemoUsers();
        grantUserPermission(users.approverUserId(), "sys:flow:view");
        grantUserPermission(users.approverUserId(), "sys:flow:edit");
        MockHttpSession flowEditor = login(users.approverUsername(), users.approverPassword());

        String seedResponse =
                mockMvc.perform(
                                get("/api/v1/approval/flows/{flowCode}", "DEMO_SINGLE_APPROVAL")
                                        .session(flowEditor))
                        .andExpect(status().isOk())
                        .andReturn()
                        .getResponse()
                        .getContentAsString();
        String draftCode =
                "TEST_FLOW_"
                        + UUID.randomUUID()
                                .toString()
                                .replace("-", "")
                                .substring(0, 12)
                                .toUpperCase(Locale.ROOT);
        var definition = (ObjectNode) objectMapper.readTree(seedResponse).path("definition");
        definition.put("flowCode", draftCode);
        mockMvc.perform(
                        put("/api/v1/approval/flows/{flowCode}", draftCode)
                                .session(flowEditor)
                                .with(csrf())
                                .contentType("application/json")
                                .content(
                                        objectMapper.writeValueAsString(
                                                Map.of(
                                                        "definition",
                                                        definition,
                                                        "expectedVersion",
                                                        0))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(0));

        String revisedNodeName = "尚未发布的草稿节点";
        ((ObjectNode) definition.path("nodes").get(0)).put("nodeName", revisedNodeName);
        mockMvc.perform(
                        put("/api/v1/approval/flows/{flowCode}", draftCode)
                                .session(flowEditor)
                                .with(csrf())
                                .contentType("application/json")
                                .content(
                                        objectMapper.writeValueAsString(
                                                Map.of(
                                                        "definition",
                                                        definition,
                                                        "expectedVersion",
                                                        0))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(1));

        mockMvc.perform(get("/api/v1/approval/flows/{flowCode}", draftCode).session(flowEditor))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DRAFT"))
                .andExpect(jsonPath("$.version").value(1))
                .andExpect(jsonPath("$.definition.nodes[0].nodeName").value(revisedNodeName));
        mockMvc.perform(get("/api/v1/approval/flows").session(flowEditor))
                .andExpect(status().isOk())
                .andExpect(
                        jsonPath("$[?(@.definition.flowCode == '%s')].version", draftCode)
                                .value(org.hamcrest.Matchers.contains(1)));
        mockMvc.perform(
                        post("/api/v1/approval/flows/{flowCode}/actions/simulate", draftCode)
                                .session(flowEditor)
                                .with(csrf())
                                .contentType("application/json")
                                .content(simulationRequest(users)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.nodes[0].nodeName").value(revisedNodeName))
                .andExpect(
                        jsonPath("$.nodes[0].approvers[0].id")
                                .value(users.approverUserId().toString()));
        mockMvc.perform(get("/api/v1/approval/flows/{flowCode}", draftCode).session(flowEditor))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DRAFT"))
                .andExpect(jsonPath("$.version").value(1));
    }

    private String simulationRequest(DemoUsers users) {
        return objectMapper.writeValueAsString(
                Map.of(
                        "docType", "DEMO_REQ",
                        "applicantUserId", users.authorUserId(),
                        "facts",
                                Map.of(
                                        "title", "試算用示例单据",
                                        "ownerOrgId", users.authorOrgId(),
                                        "applicantOrgId", users.authorOrgId(),
                                        "applicantUserId", users.authorUserId().toString(),
                                        "approverUserId", users.approverUserId().toString())));
    }
}
