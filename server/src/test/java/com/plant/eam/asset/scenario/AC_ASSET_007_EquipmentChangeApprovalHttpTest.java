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

    @org.springframework.beans.factory.annotation.Autowired
    com.plant.eam.approval.api.ApprovalCompletionProofApi proofs;

    @org.springframework.beans.factory.annotation.Autowired
    com.plant.eam.asset.app.EquipmentChangeApprovalListener callback;

    @org.springframework.beans.factory.annotation.Autowired
    org.springframework.transaction.PlatformTransactionManager transactions;

    UUID instance(UUID id) {
        return authzJdbc.queryForObject(
                "select instance_id from asset.equipment_change_approval where change_id=? order by source_version desc limit 1",
                UUID.class,
                id);
    }

    com.plant.eam.approval.api.ApprovalCompleted completed(UUID instance) {
        return authzJdbc.queryForObject(
                "select * from wf.apv_completion where instance_id=?",
                (rs, n) ->
                        new com.plant.eam.approval.api.ApprovalCompleted(
                                instance,
                                rs.getString("doc_type"),
                                rs.getObject("doc_id", UUID.class),
                                rs.getString("gate_code"),
                                com.plant.eam.approval.api.ApprovalResult.valueOf(
                                        rs.getString("result")),
                                rs.getString("last_opinion")),
                instance);
    }

    void direct(com.plant.eam.approval.api.ApprovalCompleted event) {
        com.plant.eam.asset.app.EquipmentChangeApprovalListener target =
                org.springframework.test.util.AopTestUtils.getUltimateTargetObject(callback);
        new org.springframework.transaction.support.TransactionTemplate(transactions)
                .executeWithoutResult(tx -> target.onApprovalCompleted(event));
    }

    @Test
    @DisplayName("AC-ASSET-007 退回后重提保存新实例绑定，旧实例回放及当前未完成的伪结果均不能推进申请")
    void bindsResubmissionAndIgnoresOldCompletion() throws Exception {
        UUID id = draftChange("SEAL");
        submit(id);
        UUID old = instance(id);
        returnToApplicant(pendingTask());
        await().atMost(Duration.ofSeconds(10))
                .untilAsserted(() -> assertThat(changeStatus(id)).isEqualTo("DRAFT"));
        var oldEvent = completed(old);
        long version =
                authzJdbc.queryForObject(
                        "select version from asset.equipment_change where id=?", Long.class, id);
        mockMvc.perform(
                        post("/api/v1/asset/changes/{id}/actions/submit", id)
                                .session(author)
                                .with(csrf())
                                .contentType("application/json")
                                .content("{\"version\":" + version + "}"))
                .andExpect(status().isOk());
        UUID current = instance(id);
        assertThat(current).isNotEqualTo(old);
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from asset.equipment_change_approval where change_id=?",
                                Long.class,
                                id))
                .isEqualTo(2);
        long logs =
                authzJdbc.queryForObject(
                        "select count(*) from sys.lc_state_log where doc_type='EQUIP_CHANGE' and doc_id=?",
                        Long.class,
                        id);
        direct(oldEvent);
        direct(
                new com.plant.eam.approval.api.ApprovalCompleted(
                        current,
                        "EQUIP_CHANGE",
                        id,
                        "APPROVAL",
                        com.plant.eam.approval.api.ApprovalResult.APPROVED,
                        "不存在的完成"));
        assertThat(changeStatus(id)).isEqualTo("PENDING_APPROVAL");
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.lc_state_log where doc_type='EQUIP_CHANGE' and doc_id=?",
                                Long.class,
                                id))
                .isEqualTo(logs);
        reject(pendingTask());
        await().atMost(Duration.ofSeconds(10))
                .untilAsserted(() -> assertThat(changeStatus(id)).isEqualTo("REJECTED"));
        long after =
                authzJdbc.queryForObject(
                        "select count(*) from sys.aud_log where doc_id=?", Long.class, id);
        direct(completed(current));
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.aud_log where doc_id=?", Long.class, id))
                .isEqualTo(after);
    }

    @Test
    @DisplayName("AC-ASSET-007 真实完成证明无需登录，异结果/意见无证明，只读与跨事务回执拒绝")
    void provesActualCompletionWithoutUser() throws Exception {
        UUID id = draftChange("SEAL");
        submit(id);
        reject(pendingTask());
        await().atMost(Duration.ofSeconds(10))
                .untilAsserted(() -> assertThat(changeStatus(id)).isEqualTo("REJECTED"));
        var event = completed(instance(id));
        SecurityContextHolder.clearContext();
        var tx = new org.springframework.transaction.support.TransactionTemplate(transactions);
        var proof =
                tx.execute(
                        state -> {
                            var result = proofs.prove(event).orElseThrow();
                            result.verify();
                            assertThat(
                                            proofs.prove(
                                                    new com.plant.eam.approval.api
                                                            .ApprovalCompleted(
                                                            event.instanceId(),
                                                            event.docType(),
                                                            id,
                                                            event.gateCode(),
                                                            com.plant.eam.approval.api
                                                                    .ApprovalResult.APPROVED,
                                                            event.lastOpinion())))
                                    .isEmpty();
                            assertThat(
                                            proofs.prove(
                                                    new com.plant.eam.approval.api
                                                            .ApprovalCompleted(
                                                            event.instanceId(),
                                                            event.docType(),
                                                            id,
                                                            event.gateCode(),
                                                            event.result(),
                                                            "篡改意见")))
                                    .isEmpty();
                            return result;
                        });
        assertThat(proof).isNotNull();
        assertThatThrownBy(() -> tx.executeWithoutResult(state -> proof.verify()))
                .isInstanceOf(com.plant.eam.common.api.BizException.class);
        var readOnly =
                new org.springframework.transaction.support.TransactionTemplate(transactions);
        readOnly.setReadOnly(true);
        assertThatThrownBy(() -> readOnly.executeWithoutResult(state -> proofs.prove(event)))
                .isInstanceOf(com.plant.eam.common.api.BizException.class);
    }

    @Test
    @DisplayName("AC-ASSET-007 已执行真实回调并写履历审计后申请绑定或证明晚变拒绝提交且回滚")
    void rollsBackCompletedCallbackAfterWrite() throws Exception {
        UUID id = draftChange("SEAL");
        submit(id);
        reject(pendingTask());
        await().atMost(Duration.ofSeconds(10))
                .untilAsserted(() -> assertThat(changeStatus(id)).isEqualTo("REJECTED"));
        var event = completed(instance(id));
        SecurityContextHolder.clearContext();
        String before =
                authzJdbc.queryForObject(
                        "select to_jsonb(c)::text from asset.equipment_change c where id=?",
                        String.class,
                        id);
        long auditCount =
                authzJdbc.queryForObject(
                        "select count(*) from sys.aud_log where doc_id=?", Long.class, id);
        long logCount =
                authzJdbc.queryForObject(
                        "select count(*) from sys.lc_state_log where doc_type='EQUIP_CHANGE' and doc_id=?",
                        Long.class,
                        id);
        com.plant.eam.asset.app.EquipmentChangeApprovalListener target =
                org.springframework.test.util.AopTestUtils.getUltimateTargetObject(callback);
        for (String scenario : List.of("application", "binding", "proof")) {
            var reached = new java.util.concurrent.atomic.AtomicBoolean();
            assertThatThrownBy(
                            () ->
                                    new org.springframework.transaction.support.TransactionTemplate(
                                                    transactions)
                                            .executeWithoutResult(
                                                    state -> {
                                                        // 受控同事务回放夹具：暂回到本次已绑定提交版本；整个事务预期回滚，不伪称首次真实投递。
                                                        authzJdbc.update(
                                                                "update asset.equipment_change set status='PENDING_APPROVAL',version=(select source_version+1 from asset.equipment_change_approval where instance_id=?) where id=?",
                                                                event.instanceId(),
                                                                id);
                                                        target.onApprovalCompleted(event);
                                                        assertThat(changeStatus(id))
                                                                .isEqualTo("REJECTED");
                                                        assertThat(
                                                                        authzJdbc.queryForObject(
                                                                                "select count(*) from sys.aud_log where doc_id=?",
                                                                                Long.class,
                                                                                id))
                                                                .isEqualTo(auditCount + 1);
                                                        assertThat(
                                                                        authzJdbc.queryForObject(
                                                                                "select count(*) from sys.lc_state_log where doc_type='EQUIP_CHANGE' and doc_id=?",
                                                                                Long.class,
                                                                                id))
                                                                .isEqualTo(logCount + 1);
                                                        reached.set(true);
                                                        switch (scenario) {
                                                            case "application" ->
                                                                    authzJdbc.update(
                                                                            "update asset.equipment_change set reason='晚变' where id=?",
                                                                            id);
                                                            case "binding" ->
                                                                    authzJdbc.update(
                                                                            "update asset.equipment_change_approval set gate_code='OTHER' where instance_id=?",
                                                                            event.instanceId());
                                                            default ->
                                                                    authzJdbc.update(
                                                                            "update wf.apv_completion set last_opinion='晚变' where instance_id=?",
                                                                            event.instanceId());
                                                        }
                                                    }))
                    .isInstanceOf(com.plant.eam.common.api.BizException.class);
            assertThat(reached).isTrue();
            assertThat(
                            authzJdbc.queryForObject(
                                    "select to_jsonb(c)::text from asset.equipment_change c where id=?",
                                    String.class,
                                    id))
                    .isEqualTo(before);
            assertThat(completed(event.instanceId())).isEqualTo(event);
            assertThat(
                            authzJdbc.queryForObject(
                                    "select gate_code from asset.equipment_change_approval where instance_id=?",
                                    String.class,
                                    event.instanceId()))
                    .isEqualTo("APPROVAL");
            assertThat(
                            authzJdbc.queryForObject(
                                    "select count(*) from sys.aud_log where doc_id=?",
                                    Long.class,
                                    id))
                    .isEqualTo(auditCount);
            assertThat(
                            authzJdbc.queryForObject(
                                    "select count(*) from sys.lc_state_log where doc_type='EQUIP_CHANGE' and doc_id=?",
                                    Long.class,
                                    id))
                    .isEqualTo(logCount);
        }
    }

    @Test
    @DisplayName("AC-ASSET-007 已获取真实完成回执后证明晚变提交拒绝并回滚")
    void rejectsProofMutationBeforeCommit() throws Exception {
        UUID id = draftChange("SEAL");
        submit(id);
        reject(pendingTask());
        await().atMost(Duration.ofSeconds(10))
                .untilAsserted(() -> assertThat(changeStatus(id)).isEqualTo("REJECTED"));
        var event = completed(instance(id));
        SecurityContextHolder.clearContext();
        var reached = new java.util.concurrent.atomic.AtomicBoolean();
        assertThatThrownBy(
                        () ->
                                new org.springframework.transaction.support.TransactionTemplate(
                                                transactions)
                                        .executeWithoutResult(
                                                state -> {
                                                    var proof = proofs.prove(event).orElseThrow();
                                                    proof.verify();
                                                    reached.set(true);
                                                    authzJdbc.update(
                                                            "update wf.apv_completion set last_opinion='晚变' where instance_id=?",
                                                            event.instanceId());
                                                }))
                .isInstanceOf(com.plant.eam.common.api.BizException.class);
        assertThat(reached).isTrue();
        assertThat(completed(event.instanceId())).isEqualTo(event);
        assertThat(
                        authzJdbc.queryForObject(
                                "select has_table_privilege('eam_app','wf.apv_completion','UPDATE') or has_table_privilege('eam_app','wf.apv_completion','DELETE')",
                                Boolean.class))
                .isFalse();
    }
}
