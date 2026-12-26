package com.plant.eam.asset.support;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.plant.eam.authz.support.AuthzScenarioSupport;
import java.util.*;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.core.context.SecurityContextHolder;
import tools.jackson.databind.node.ObjectNode;

public abstract class EquipmentReviewSupport extends AuthzScenarioSupport {
    protected UUID reviewer;
    protected MockHttpSession reviewerSession;

    protected void prepareReview() throws Exception {
        if (reviewer != null) return;
        var ctx = SecurityContextHolder.getContext();
        SecurityContextHolder.clearContext();
        try {
            var users = createDemoUsers();
            reviewer = users.authorUserId();
            grantUserPermission(reviewer, "asset:equipment:confirm");
            grantUserPermission(reviewer, "asset:equipment:view");
            authzJdbc.update(
                    "insert into sys.auth_scope_rule(id,role_id,access,doc_types,org_scope,specialty_scope,domain_scope,version) values(?,?,'WRITE',ARRAY['EQUIPMENT']::varchar(40)[],'ALL','ALL','ALL',0)",
                    UUID.randomUUID(),
                    authorRoleId(users));
            reviewerSession = login(users.authorUsername(), users.authorPassword());
            for (var p : List.of("sys:flow:view", "sys:flow:edit", "sys:flow:publish"))
                grantUserPermission(users.approverUserId(), p);
            var manager = login(users.approverUsername(), users.approverPassword());
            var def = flowDefinition(manager, "DEMO_SINGLE_APPROVAL").deepCopy();
            def.put("flowCode", "ASSET_MASTER_CONFIRM")
                    .put("docType", "EQUIP_MASTER")
                    .put("name", "虚构设备组确认");
            var node = (ObjectNode) def.path("nodes").get(0);
            var user = objectMapper.createObjectNode().put("type", "USERS");
            user.putArray("userIds").add(reviewer.toString());
            node.set("approvers", objectMapper.createArrayNode().add(user));
            node.set("fallback", objectMapper.createArrayNode().add(user));
            node.put("excludeApplicant", true);
            publishFlow(manager, def);
        } finally {
            SecurityContextHolder.setContext(ctx);
        }
    }

    protected UUID submitMaster(MockHttpSession applicant, UUID id, String body) throws Exception {
        prepareReview();
        var result =
                mockMvc.perform(
                                post("/api/v1/asset/equipment-reviews/"
                                                + (id == null
                                                        ? "actions/submit-create"
                                                        : id + "/actions/submit-update"))
                                        .session(applicant)
                                        .with(csrf())
                                        .contentType("application/json")
                                        .content(body))
                        .andExpect(status().isOk())
                        .andReturn();
        return objectMapper.readValue(result.getResponse().getContentAsString(), UUID.class);
    }

    protected void confirmReview(UUID id) throws Exception {
        var ctx = SecurityContextHolder.getContext();
        SecurityContextHolder.clearContext();
        try {
            var task =
                    authzJdbc.queryForObject(
                            "select t.id from wf.apv_task t join asset.equipment_review r on t.instance_id=r.instance_id where r.id=? and t.assignee_user_id=? and t.status='PENDING'",
                            UUID.class,
                            id,
                            reviewer);
            approve(reviewerSession, task);
        } finally {
            SecurityContextHolder.setContext(ctx);
        }
    }
}
