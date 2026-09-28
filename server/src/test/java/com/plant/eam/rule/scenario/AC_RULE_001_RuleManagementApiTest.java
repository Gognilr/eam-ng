package com.plant.eam.rule.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.plant.eam.rule.app.RuleSimulationService;
import com.plant.eam.support.DemoIntegrationTest;
import com.plant.eam.support.DemoScenarioSupport;
import com.plant.eam.support.DemoScenarioSupport.DemoUsers;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.result.MockMvcResultMatchers;
import tools.jackson.databind.JsonNode;

@DemoIntegrationTest
class AC_RULE_001_RuleManagementApiTest extends DemoScenarioSupport {

    private static final String TYPE_CODE = "DEMO_APPROVAL_FLOW";

    @Autowired private RuleSimulationService simulationService;

    @Test
    @DisplayName("AC-RULE-001 规则草稿缺少兜底行时校验和发布都被拒绝")
    void ruleManagementApiPreservesVersionsScopesAndHistory() throws Exception {
        DemoUsers users = createDemoUsers();
        grantRulePermissions(
                users.authorUserId(), "sys:rule:view", "sys:rule:edit", "sys:rule:publish");
        grantRulePermissions(users.approverUserId(), "sys:rule:view");
        MockHttpSession author = login(users.authorUsername(), users.authorPassword());
        MockHttpSession reader = login(users.approverUsername(), users.approverPassword());

        JsonNode menuResponse =
                read(
                        mockMvc.perform(get("/api/v1/iam/auth/me").session(author))
                                .andExpect(status().isOk())
                                .andReturn());
        assertThat(menuResponse.path("menus").toString()).contains("/rule/sets");

        JsonNode initialDetail =
                read(
                        mockMvc.perform(
                                        get("/api/v1/rule/sets/{typeCode}", TYPE_CODE)
                                                .session(author))
                                .andExpect(status().isOk())
                                .andReturn());
        UUID originalVersionId = UUID.fromString(initialDetail.path("currentVersionId").asString());
        UUID oldDocumentId = createRequest(users, author);
        JsonNode draft =
                read(
                        mockMvc.perform(
                                        post("/api/v1/rule/sets/{typeCode}/versions", TYPE_CODE)
                                                .session(author)
                                                .with(csrf())
                                                .contentType("application/json")
                                                .content("{\"changeNote\":\"规则维护验收\"}"))
                                .andExpect(status().isCreated())
                                .andReturn());
        UUID draftId = UUID.fromString(draft.path("id").asString());
        UUID removedSeedRowId = UUID.fromString(draft.path("rows").get(0).path("id").asString());
        long draftVersion = draft.path("version").asLong();

        JsonNode emptyDraft = updateDraft(author, draftId, draftVersion, List.of());
        long emptyVersion = emptyDraft.path("version").asLong();
        mockMvc.perform(
                        post("/api/v1/rule/versions/{id}/actions/validate", draftId)
                                .session(author)
                                .with(csrf()))
                .andExpect(status().isUnprocessableEntity());
        mockMvc.perform(
                        post("/api/v1/rule/versions/{id}/actions/publish", draftId)
                                .session(author)
                                .with(csrf())
                                .contentType("application/json")
                                .content(publishRequest(emptyVersion)))
                .andExpect(status().isUnprocessableEntity());
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select count(*) from sys.rule_row where id = ? and deleted_at is not null and deleted_by is not null",
                                Integer.class,
                                removedSeedRowId))
                .isEqualTo(1);

        JsonNode repairedDraft =
                updateDraft(
                        author,
                        draftId,
                        emptyVersion,
                        List.of(ruleRow(null, "DEMO_SINGLE_APPROVAL")));
        mockMvc.perform(
                        post("/api/v1/rule/versions/{id}/actions/validate", draftId)
                                .session(author)
                                .with(csrf()))
                .andExpect(status().isOk())
                .andExpect(MockMvcResultMatchers.jsonPath("$.valid").value(true));
        JsonNode published =
                read(
                        mockMvc.perform(
                                        post("/api/v1/rule/versions/{id}/actions/publish", draftId)
                                                .session(author)
                                                .with(csrf())
                                                .contentType("application/json")
                                                .content(
                                                        publishRequest(
                                                                repairedDraft
                                                                        .path("version")
                                                                        .asLong())))
                                .andExpect(status().isOk())
                                .andReturn());
        UUID currentVersionId = UUID.fromString(published.path("id").asString());
        assertThat(currentVersionId).isNotEqualTo(originalVersionId);

        mockMvc.perform(
                        get("/api/v1/rule/decisions")
                                .param("docType", "DEMO_REQ")
                                .param("docId", oldDocumentId.toString())
                                .session(reader))
                .andExpect(status().isNotFound());
        submit(author, oldDocumentId);
        UUID newDocumentId = createRequest(users, author);
        submit(author, newDocumentId);
        JsonNode oldDecision =
                read(
                        mockMvc.perform(
                                        get("/api/v1/rule/decisions")
                                                .param("docType", "DEMO_REQ")
                                                .param("docId", oldDocumentId.toString())
                                                .session(author))
                                .andExpect(status().isOk())
                                .andReturn());
        JsonNode newDecision =
                read(
                        mockMvc.perform(
                                        get("/api/v1/rule/decisions")
                                                .param("docType", "DEMO_REQ")
                                                .param("docId", newDocumentId.toString())
                                                .session(author))
                                .andExpect(status().isOk())
                                .andReturn());
        assertThat(oldDecision.get(0).path("versionId").asString())
                .isEqualTo(originalVersionId.toString());
        assertThat(newDecision.get(0).path("versionId").asString())
                .isEqualTo(currentVersionId.toString());
        JsonNode batchDraft =
                read(
                        mockMvc.perform(
                                        post("/api/v1/rule/sets/{typeCode}/versions", TYPE_CODE)
                                                .session(author)
                                                .with(csrf())
                                                .contentType("application/json")
                                                .content("{\"changeNote\":\"历史试算验收\"}"))
                                .andExpect(status().isCreated())
                                .andReturn());
        UUID batchDraftId = UUID.fromString(batchDraft.path("id").asString());
        JsonNode batchRow = batchDraft.path("rows").get(0);
        JsonNode updatedBatchDraft =
                updateDraft(
                        author,
                        batchDraftId,
                        batchDraft.path("version").asLong(),
                        List.of(ruleRow(batchRow.path("id").asString(), "DEMO_BATCH_CHANGED")));
        UUID jobId =
                UUID.fromString(
                        read(mockMvc.perform(
                                                post(
                                                                "/api/v1/rule/versions/{id}/actions/batch-simulate",
                                                                batchDraftId)
                                                        .session(author)
                                                        .with(csrf()))
                                        .andExpect(status().isAccepted())
                                        .andReturn())
                                .path("id")
                                .asString());

        await().atMost(Duration.ofSeconds(15))
                .untilAsserted(
                        () -> {
                            simulationService.processPending();
                            assertThat(simulationStatus(jobId)).isEqualTo("COMPLETED");
                        });

        JsonNode differences =
                read(
                        mockMvc.perform(
                                        get("/api/v1/rule/simulations/{id}/differences", jobId)
                                                .param("page", "1")
                                                .param("size", "20")
                                                .session(author))
                                .andExpect(status().isOk())
                                .andReturn());
        assertThat(differences.path("total").asLong()).isGreaterThanOrEqualTo(2);
        assertThat(
                        differences
                                .path("items")
                                .get(0)
                                .path("draftOutputs")
                                .path("flowCode")
                                .asString())
                .isEqualTo("DEMO_BATCH_CHANGED");
        mockMvc.perform(get("/api/v1/rule/simulations/{id}", jobId).session(reader))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/v1/rule/simulations/{id}/differences", jobId).session(reader))
                .andExpect(status().isNotFound());
        assertThat(updatedBatchDraft.path("version").asLong())
                .isEqualTo(batchDraft.path("version").asLong() + 1);
    }

    @Test
    @DisplayName("AC-RULE-002 发布新版本后新建单据使用新版本，既有单据继续使用锁定版本")
    void newlyCreatedDocumentsPinThePublishedRuleVersion() throws Exception {
        DemoUsers users = createDemoUsers();
        grantRulePermissions(
                users.authorUserId(), "sys:rule:view", "sys:rule:edit", "sys:rule:publish");
        MockHttpSession author = login(users.authorUsername(), users.authorPassword());

        JsonNode initialDetail =
                read(
                        mockMvc.perform(
                                        get("/api/v1/rule/sets/{typeCode}", TYPE_CODE)
                                                .session(author))
                                .andExpect(status().isOk())
                                .andReturn());
        UUID originalVersionId = UUID.fromString(initialDetail.path("currentVersionId").asString());
        UUID oldDocumentId = createRequest(users, author);
        JsonNode draft =
                read(
                        mockMvc.perform(
                                        post("/api/v1/rule/sets/{typeCode}/versions", TYPE_CODE)
                                                .session(author)
                                                .with(csrf())
                                                .contentType("application/json")
                                                .content("{\"changeNote\":\"版本锁定验收\"}"))
                                .andExpect(status().isCreated())
                                .andReturn());
        JsonNode updatedDraft =
                updateDraft(
                        author,
                        UUID.fromString(draft.path("id").asString()),
                        draft.path("version").asLong(),
                        List.of(
                                ruleRow(
                                        draft.path("rows").get(0).path("id").asString(),
                                        "DEMO_SINGLE_APPROVAL")));
        JsonNode published =
                read(
                        mockMvc.perform(
                                        post(
                                                        "/api/v1/rule/versions/{id}/actions/publish",
                                                        draft.path("id").asString())
                                                .session(author)
                                                .with(csrf())
                                                .contentType("application/json")
                                                .content(
                                                        publishRequest(
                                                                updatedDraft
                                                                        .path("version")
                                                                        .asLong())))
                                .andExpect(status().isOk())
                                .andReturn());
        UUID newVersionId = UUID.fromString(published.path("id").asString());

        submit(author, oldDocumentId);
        UUID newDocumentId = createRequest(users, author);
        submit(author, newDocumentId);

        assertThat(decisionVersion(author, oldDocumentId)).isEqualTo(originalVersionId);
        assertThat(decisionVersion(author, newDocumentId)).isEqualTo(newVersionId);
    }

    @Test
    @DisplayName("AC-RULE-003 批量试算列出新旧规则版本结果不同的历史单据并限制任务创建者")
    void batchSimulationListsDifferencesOnlyForTheCreator() throws Exception {
        DemoUsers users = createDemoUsers();
        grantRulePermissions(users.authorUserId(), "sys:rule:view", "sys:rule:edit");
        grantRulePermissions(users.approverUserId(), "sys:rule:view");
        MockHttpSession author = login(users.authorUsername(), users.authorPassword());
        MockHttpSession reader = login(users.approverUsername(), users.approverPassword());
        UUID firstDocumentId = createRequest(users, author);
        submit(author, firstDocumentId);
        UUID secondDocumentId = createRequest(users, author);
        submit(author, secondDocumentId);

        JsonNode draft =
                read(
                        mockMvc.perform(
                                        post("/api/v1/rule/sets/{typeCode}/versions", TYPE_CODE)
                                                .session(author)
                                                .with(csrf())
                                                .contentType("application/json")
                                                .content("{\"changeNote\":\"批量试算验收\"}"))
                                .andExpect(status().isCreated())
                                .andReturn());
        updateDraft(
                author,
                UUID.fromString(draft.path("id").asString()),
                draft.path("version").asLong(),
                List.of(
                        ruleRow(
                                draft.path("rows").get(0).path("id").asString(),
                                "DEMO_BATCH_CHANGED")));
        UUID jobId =
                UUID.fromString(
                        read(mockMvc.perform(
                                                post(
                                                                "/api/v1/rule/versions/{id}/actions/batch-simulate",
                                                                draft.path("id").asString())
                                                        .session(author)
                                                        .with(csrf()))
                                        .andExpect(status().isAccepted())
                                        .andReturn())
                                .path("id")
                                .asString());

        await().atMost(Duration.ofSeconds(15))
                .untilAsserted(
                        () -> {
                            simulationService.processPending();
                            assertThat(simulationStatus(jobId)).isEqualTo("COMPLETED");
                        });
        JsonNode differences =
                read(
                        mockMvc.perform(
                                        get("/api/v1/rule/simulations/{id}/differences", jobId)
                                                .param("page", "1")
                                                .param("size", "20")
                                                .session(author))
                                .andExpect(status().isOk())
                                .andReturn());
        assertThat(differences.path("total").asLong()).isGreaterThanOrEqualTo(2);
        assertThat(
                        differences
                                .path("items")
                                .get(0)
                                .path("draftOutputs")
                                .path("flowCode")
                                .asString())
                .isEqualTo("DEMO_BATCH_CHANGED");
        mockMvc.perform(get("/api/v1/rule/simulations/{id}", jobId).session(reader))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/v1/rule/simulations/{id}/differences", jobId).session(reader))
                .andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("AC-RULE-005 有单据读取范围的用户可以查看该单据规则版本和命中行依据")
    void decisionHistoryShowsThePinnedVersionAndMatchedRows() throws Exception {
        DemoUsers users = createDemoUsers();
        grantRulePermissions(users.authorUserId(), "sys:rule:view");
        MockHttpSession author = login(users.authorUsername(), users.authorPassword());
        UUID documentId = createRequest(users, author);
        submit(author, documentId);

        JsonNode decisions =
                read(
                        mockMvc.perform(
                                        get("/api/v1/rule/decisions")
                                                .param("docType", "DEMO_REQ")
                                                .param("docId", documentId.toString())
                                                .session(author))
                                .andExpect(status().isOk())
                                .andReturn());

        assertThat(decisions).hasSize(1);
        assertThat(decisions.get(0).path("versionId").asString()).isNotBlank();
        assertThat(decisions.get(0).path("matchedRowIds").size()).isEqualTo(1);
        assertThat(decisions.get(0).path("factsDigest").isObject()).isTrue();
    }

    private JsonNode updateDraft(
            MockHttpSession session, UUID versionId, long version, List<Map<String, Object>> rows)
            throws Exception {
        Map<String, Object> body =
                Map.of(
                        "hitPolicy",
                        "FIRST",
                        "rows",
                        rows,
                        "changeNote",
                        "规则维护验收",
                        "version",
                        version);
        return read(
                mockMvc.perform(
                                put("/api/v1/rule/versions/{id}", versionId)
                                        .session(session)
                                        .with(csrf())
                                        .contentType("application/json")
                                        .content(objectMapper.writeValueAsString(body)))
                        .andExpect(status().isOk())
                        .andReturn());
    }

    private Map<String, Object> ruleRow(String id, String flowCode) {
        Map<String, Object> row = new java.util.LinkedHashMap<>();
        if (id != null) row.put("id", id);
        row.put("sequence", 1);
        row.put("name", "兜底审批流");
        row.put("condition", Map.of("always", true));
        row.put("outputs", Map.of("flowCode", flowCode));
        row.put("enabled", true);
        row.put("remark", "规则 API 场景");
        return row;
    }

    private String publishRequest(long version) throws Exception {
        return objectMapper.writeValueAsString(
                Map.of("changeNote", "发布规则 API 验收版本", "version", version));
    }

    private void grantRulePermissions(UUID userId, String... permissions) {
        UUID roleId =
                jdbcTemplate.queryForObject(
                        "select apr.role_id from sys.iam_user u join sys.org_person_post opp on opp.person_id = u.person_id join sys.auth_post_role apr on apr.post_id = opp.post_id where u.id = ?",
                        UUID.class,
                        userId);
        for (String permission : permissions) {
            jdbcTemplate.update(
                    "insert into sys.auth_role_permission (role_id, permission_code) values (?, ?)",
                    roleId,
                    permission);
        }
    }

    private JsonNode read(MvcResult result) throws Exception {
        return objectMapper.readTree(result.getResponse().getContentAsByteArray());
    }

    private String simulationStatus(UUID jobId) {
        return jdbcTemplate.queryForObject(
                "select status from sys.rule_simulation_job where id = ?", String.class, jobId);
    }

    private UUID decisionVersion(MockHttpSession session, UUID documentId) throws Exception {
        JsonNode decisions =
                read(
                        mockMvc.perform(
                                        get("/api/v1/rule/decisions")
                                                .param("docType", "DEMO_REQ")
                                                .param("docId", documentId.toString())
                                                .session(session))
                                .andExpect(status().isOk())
                                .andReturn());
        return UUID.fromString(decisions.get(0).path("versionId").asString());
    }

    private static org.springframework.test.web.servlet.request.RequestPostProcessor csrf() {
        return org.springframework.security.test.web.servlet.request
                .SecurityMockMvcRequestPostProcessors.csrf();
    }
}
