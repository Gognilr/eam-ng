package com.plant.eam.approval.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.plant.eam.support.DemoIntegrationTest;
import com.plant.eam.support.DemoScenarioSupport;
import com.plant.eam.support.DemoScenarioSupport.DemoUsers;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpSession;
import tools.jackson.databind.node.ObjectNode;

@DemoIntegrationTest
class AC_APV_007_SignatureReauthenticationTest extends DemoScenarioSupport {

    @Test
    @DisplayName("AC-APV-007 签名必需节点在审批前验证当前账号口令且不保存口令")
    void requiresCurrentPasswordBeforeApprovingSignatureNode() throws Exception {
        DemoUsers users = createDemoUsers();
        grantUserPermission(users.approverUserId(), "sys:flow:view");
        grantUserPermission(users.approverUserId(), "sys:flow:edit");
        grantUserPermission(users.approverUserId(), "sys:flow:publish");
        MockHttpSession admin = login(users.approverUsername(), users.approverPassword());

        var flowResponse =
                mockMvc.perform(get("/api/v1/approval/flows/DEMO_SINGLE_APPROVAL").session(admin))
                        .andExpect(status().isOk())
                        .andReturn();
        ObjectNode definition =
                (ObjectNode)
                        objectMapper
                                .readTree(flowResponse.getResponse().getContentAsString())
                                .get("definition");
        ((ObjectNode) definition.path("nodes").get(0)).put("signatureRequired", true);
        ObjectNode saveDraft = objectMapper.createObjectNode();
        saveDraft.set("definition", definition);
        saveDraft.put("expectedVersion", -1);
        var draftResponse =
                mockMvc.perform(
                                put("/api/v1/approval/flows/DEMO_SINGLE_APPROVAL")
                                        .session(admin)
                                        .with(
                                                org.springframework.security.test.web.servlet
                                                        .request
                                                        .SecurityMockMvcRequestPostProcessors
                                                        .csrf())
                                        .contentType("application/json")
                                        .content(objectMapper.writeValueAsString(saveDraft)))
                        .andExpect(status().isOk())
                        .andReturn();
        var draft = objectMapper.readTree(draftResponse.getResponse().getContentAsString());
        mockMvc.perform(
                        post("/api/v1/approval/flows/DEMO_SINGLE_APPROVAL/actions/publish")
                                .session(admin)
                                .with(
                                        org.springframework.security.test.web.servlet.request
                                                .SecurityMockMvcRequestPostProcessors.csrf())
                                .contentType("application/json")
                                .content(
                                        objectMapper.writeValueAsString(
                                                Map.of(
                                                        "versionId",
                                                                draft.get("versionId").asString(),
                                                        "version", draft.get("version").asLong(),
                                                        "changeNote", "验证签名节点的口令二次确认"))))
                .andExpect(status().isOk());

        MockHttpSession author = login(users.authorUsername(), users.authorPassword());
        var docId = createRequest(users, author);
        submit(author, docId);
        UUID taskId = pendingTaskId(users.approverUserId());
        long taskVersion = approvalTaskVersion(taskId);

        approveWith(admin, taskId, taskVersion, null)
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("APV-011"));
        approveWith(admin, taskId, taskVersion, "invalid-temporary-credential")
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("APV-012"));
        approveWith(admin, taskId, taskVersion, users.approverPassword())
                .andExpect(status().isOk());

        assertThat(
                        jdbcTemplate.queryForObject(
                                "select count(*) from wf.apv_action_log where opinion = ?",
                                Integer.class,
                                users.approverPassword()))
                .isZero();
    }

    private org.springframework.test.web.servlet.ResultActions approveWith(
            MockHttpSession session, UUID taskId, long version, String credential)
            throws Exception {
        ObjectNode body = objectMapper.createObjectNode();
        body.put("version", version);
        body.put("opinion", "同意");
        if (credential != null) body.put("credential", credential);
        return mockMvc.perform(
                post("/api/v1/approval/tasks/{id}/actions/approve", taskId)
                        .session(session)
                        .with(
                                org.springframework.security.test.web.servlet.request
                                        .SecurityMockMvcRequestPostProcessors.csrf())
                        .contentType("application/json")
                        .content(objectMapper.writeValueAsString(body)));
    }
}
