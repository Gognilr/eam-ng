package com.plant.eam.asset.scenario;

import static org.assertj.core.api.Assertions.*;
import static org.awaitility.Awaitility.await;
import static org.hamcrest.Matchers.contains;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.plant.eam.authz.support.AuthzScenarioSupport;
import com.plant.eam.support.DemoIntegrationTest;
import com.plant.eam.support.DemoScenarioSupport.DemoUsers;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.core.context.SecurityContextHolder;

@DemoIntegrationTest
@DisplayName("AC-ASSET-007 设备变动申请审批接入：规则集选流、审批通过/驳回/退回")
class AC_ASSET_007_EquipmentChangeApprovalHttpTest extends AuthzScenarioSupport {
    static final AtomicInteger codes = new AtomicInteger(7400000);

    DemoUsers users;
    UUID role;
    MockHttpSession author;
    MockHttpSession approver;

    @BeforeEach
    void setUp() throws Exception {
        users = createDemoUsers();
        role = authorRoleId(users);
        authzJdbc.update(
                "insert into sys.auth_role_permission(role_id,permission_code) values(?,?)",
                role,
                "asset:change:view");
        authzJdbc.update(
                "insert into sys.auth_role_permission(role_id,permission_code) values(?,?)",
                role,
                "asset:change:apply");
        scopeRule("WRITE", "EQUIP_CHANGE", "D-A");
        // 审批人具备 sys:flow:admin，兜底策略可解析出非申请人审批人。
        grantUserPermission(users.approverUserId(), "sys:flow:admin");
        author = login(users.authorUsername(), users.authorPassword());
        approver = login(users.approverUsername(), users.approverPassword());
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    void scopeRule(String access, String docType, String domain) {
        authzJdbc.update(
                "insert into sys.auth_scope_rule(id,role_id,access,doc_types,org_scope,specialty_scope,specialty_codes,domain_scope,domain_codes,version) values(?,?,?,ARRAY[?]::varchar(40)[],'ALL','SPECIFIED',ARRAY['S-A']::varchar(32)[],'SPECIFIED',ARRAY[?]::varchar(32)[],0)",
                UUID.randomUUID(),
                role,
                access,
                docType,
                domain);
    }

    UUID equipment() {
        UUID classification = UUID.randomUUID();
        UUID id = UUID.randomUUID();
        authzJdbc.update(
                "insert into asset.equip_class(id,path,level,code,name,specialty_code,domain_code) values(?,?,1,?,'变动申请分类','S-A','D-A')",
                classification,
                "/" + classification + "/",
                classification.toString());
        authzJdbc.update(
                "insert into asset.equipment(id,equip_code,name,class_id,specialty_code,domain_code,use_status,owner_org_id) values(?,?,'变动申请设备',?,'S-A','D-A','STANDBY',?)",
                id,
                String.format(Locale.ROOT, "EQ%07d", codes.incrementAndGet()),
                classification,
                users.authorOrgId());
        return id;
    }

    UUID draftChange(String changeType) {
        return authzJdbc.queryForObject(
                "insert into asset.equipment_change(doc_no,status,change_type,equipment_id,equipment_code,equipment_name,owner_org_id,from_owner_org_id,specialty_code,domain_code,reason,status_before,applicant_id,applicant_name,applicant_org_id,version,rule_versions) values(?,'DRAFT',?,?,'EQ0000001','变动申请设备',?,?,'S-A','D-A','申请原原因','STANDBY',?,'申请原姓名',?,0,jsonb_build_object('ASSET_CHANGE_FLOW',(select v.id from sys.rule_set s join sys.rule_set_version v on v.rule_set_id=s.id where s.type_code='ASSET_CHANGE_FLOW' and v.status='PUBLISHED' limit 1))) returning id",
                UUID.class,
                UUID.randomUUID().toString(),
                changeType,
                equipment(),
                users.authorOrgId(),
                users.authorOrgId(),
                users.authorUserId(),
                users.authorOrgId());
    }

    void submit(UUID id) throws Exception {
        mockMvc.perform(
                        post("/api/v1/asset/changes/{id}/actions/submit", id)
                                .session(author)
                                .with(csrf())
                                .contentType("application/json")
                                .content("{\"version\":0}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PENDING_APPROVAL"));
    }

    void reject(UUID taskId) throws Exception {
        mockMvc.perform(
                        post("/api/v1/approval/tasks/{id}/actions/reject", taskId)
                                .session(approver)
                                .with(csrf())
                                .contentType("application/json")
                                .content(
                                        objectMapper.writeValueAsString(
                                                Map.of(
                                                        "version",
                                                        approvalTaskVersion(taskId),
                                                        "opinion",
                                                        "验收驳回"))))
                .andExpect(status().is2xxSuccessful());
    }

    void returnToApplicant(UUID taskId) throws Exception {
        mockMvc.perform(
                        post("/api/v1/approval/tasks/{id}/actions/return", taskId)
                                .session(approver)
                                .with(csrf())
                                .contentType("application/json")
                                .content(
                                        objectMapper.writeValueAsString(
                                                Map.of(
                                                        "version",
                                                        approvalTaskVersion(taskId),
                                                        "targetNodeCode",
                                                        "APPLICANT",
                                                        "opinion",
                                                        "请补充资料"))))
                .andExpect(status().is2xxSuccessful());
    }

    String changeStatus(UUID id) {
        return authzJdbc.queryForObject(
                "select status from asset.equipment_change where id=?", String.class, id);
    }

    String instanceStatus(UUID id) {
        return authzJdbc.queryForObject(
                "select status from wf.apv_instance where doc_type='EQUIP_CHANGE' and doc_id=?",
                String.class,
                id);
    }

    String instanceFlowCode(UUID id) {
        return authzJdbc.queryForObject(
                "select flow_code from wf.apv_instance where doc_type='EQUIP_CHANGE' and doc_id=?",
                String.class,
                id);
    }

    UUID pendingTask() {
        return pendingTaskId(users.approverUserId());
    }

    @Test
    @DisplayName("AC-ASSET-007 提交按规则集选定 ASSET_CHANGE_STD，逐节点通过后申请转为 APPROVED")
    void approvesThroughSelectedFlow() throws Exception {
        UUID id = draftChange("SEAL");
        submit(id);
        assertThat(instanceFlowCode(id)).isEqualTo("ASSET_CHANGE_STD");
        assertThat(pendingTask()).isNotNull();
        approve(approver, pendingTask());
        await().atMost(Duration.ofSeconds(10))
                .untilAsserted(() -> assertThat(pendingTask()).isNotNull());
        approve(approver, pendingTask());
        await().atMost(Duration.ofSeconds(10))
                .untilAsserted(() -> assertThat(changeStatus(id)).isEqualTo("APPROVED"));
        assertThat(instanceStatus(id)).isEqualTo("APPROVED");
        mockMvc.perform(get("/api/v1/asset/changes/{id}", id).session(author))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("APPROVED"))
                .andExpect(jsonPath("$.availableActions[*].code", contains("cancel")));
    }

    @Test
    @DisplayName("AC-ASSET-007 驳回使申请转为 REJECTED")
    void rejectMapsToRejected() throws Exception {
        UUID id = draftChange("SEAL");
        submit(id);
        reject(pendingTask());
        await().atMost(Duration.ofSeconds(10))
                .untilAsserted(() -> assertThat(changeStatus(id)).isEqualTo("REJECTED"));
        assertThat(instanceStatus(id)).isEqualTo("REJECTED");
    }

    @Test
    @DisplayName("AC-ASSET-007 退回申请人使申请回到 DRAFT")
    void returnMapsToDraft() throws Exception {
        UUID id = draftChange("SEAL");
        submit(id);
        returnToApplicant(pendingTask());
        await().atMost(Duration.ofSeconds(10))
                .untilAsserted(() -> assertThat(changeStatus(id)).isEqualTo("DRAFT"));
        assertThat(instanceStatus(id)).isEqualTo("RETURNED");
    }
}
