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
import java.sql.SQLException;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import org.springframework.dao.DataAccessException;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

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
        noChangeTodo(author);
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
        noChangeTodo(author);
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

    private void noChangeTodo(MockHttpSession session) throws Exception {
        mockMvc.perform(get("/api/v1/lifecycle/todos").session(session).param("limit", "10"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.docType == 'EQUIP_CHANGE')]").isEmpty());
        mockMvc.perform(get("/api/v1/lifecycle/todos/count").session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$['asset.change.returned']").value(0));
    }

    private void returnedTodo(UUID id) throws Exception {
        mockMvc.perform(get("/api/v1/lifecycle/todos").session(author).param("limit", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].docType").value("EQUIP_CHANGE"))
                .andExpect(jsonPath("$[0].docId").value(id.toString()))
                .andExpect(
                        jsonPath("$[0].docNo")
                                .value(
                                        authzJdbc.queryForObject(
                                                "select doc_no from asset.equipment_change where id=?",
                                                String.class,
                                                id)))
                .andExpect(jsonPath("$[0].todoType").value("RETURNED"))
                .andExpect(jsonPath("$[0].route").value("/asset/changes/" + id))
                .andExpect(jsonPath("$[0].dueAt").doesNotExist());
        mockMvc.perform(get("/api/v1/lifecycle/todos/count").session(author))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$['asset.change.returned']").value(1));
    }

    @Test
    @DisplayName("AC-ASSET-007 审批待办只给当前经办人，退回转申请人待办，详情撤销后立即移除")
    void routesPendingAndReturnedWorkToActualActors() throws Exception {
        UUID id = draftChange("SEAL");
        noChangeTodo(author);
        submit(id);
        var task = pendingTask();
        mockMvc.perform(get("/api/v1/approval/todo").session(approver))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[*].id", contains(task.toString())));
        mockMvc.perform(get("/api/v1/approval/todo").session(author))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items").isEmpty());
        noChangeTodo(approver);
        noChangeTodo(author);
        returnToApplicant(task);
        await().atMost(Duration.ofSeconds(10))
                .untilAsserted(() -> assertThat(changeStatus(id)).isEqualTo("DRAFT"));
        mockMvc.perform(get("/api/v1/approval/todo").session(approver))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items").isEmpty());
        noChangeTodo(approver);
        returnedTodo(id);
        mockMvc.perform(get("/api/v1/asset/changes/{id}", id).session(author))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(2))
                .andExpect(jsonPath("$.availableActions[*].code", contains("submit", "cancel")));
        mockMvc.perform(
                        post("/api/v1/asset/changes/{id}/actions/cancel", id)
                                .session(author)
                                .with(csrf())
                                .contentType("application/json")
                                .content(
                                        """
                        {"version":2,"reason":"退回后撤销"}
                        """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CANCELLED"));
        noChangeTodo(author);
    }

    @Test
    @DisplayName("AC-ASSET-007 退回待办必须匹配申请人、本轮版本和审批事实，失去写范围后无列表和计数")
    void rejectsStaleReturnsAndLossOfScope() throws Exception {
        UUID id = draftChange("SEAL");
        submit(id);
        returnToApplicant(pendingTask());
        await().atMost(Duration.ofSeconds(10))
                .untilAsserted(() -> assertThat(changeStatus(id)).isEqualTo("DRAFT"));
        returnedTodo(id);
        // 测试库受控反例：标题、草稿或历史退回单独存在不构成待办。
        authzJdbc.update("update asset.equipment_change set version=3 where id=?", id);
        noChangeTodo(author);
        authzJdbc.update(
                "update asset.equipment_change set version=2,applicant_id=? where id=?",
                users.approverUserId(),
                id);
        noChangeTodo(author);
        authzJdbc.update(
                "update asset.equipment_change set applicant_id=? where id=?",
                users.authorUserId(),
                id);
        UUID instance = instance(id);
        authzJdbc.update(
                "update wf.apv_completion set last_opinion='不一致' where instance_id=?", instance);
        noChangeTodo(author);
        authzJdbc.update(
                "update wf.apv_completion set last_opinion='请补充资料' where instance_id=?", instance);
        returnedTodo(id);
        authzJdbc.update(
                "update sys.auth_scope_rule set access='READ' where role_id=? and doc_types=ARRAY['EQUIP_CHANGE']::varchar(40)[]",
                role);
        authzJdbc.update("update sys.auth_version set version=version+1 where id=1");
        noChangeTodo(author);
        mockMvc.perform(get("/api/v1/asset/changes/{id}", id).session(author))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.availableActions").isEmpty());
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
        returnedTodo(id);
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
        noChangeTodo(author);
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
    @DisplayName("AC-ASSET-007 运行角色仅追加完成事实时可取真实回执，实例并发写仍被锁定")
    void runtimeRoleCanProveAppendOnlyCompletionWithoutLosingInstanceLock() throws Exception {
        UUID id = draftChange("SEAL");
        submit(id);
        returnToApplicant(pendingTask());
        await().atMost(Duration.ofSeconds(10))
                .untilAsserted(() -> assertThat(changeStatus(id)).isEqualTo("DRAFT"));
        var event = completed(instance(id));
        UUID completionId =
                authzJdbc.queryForObject(
                        "select id from wf.apv_completion where instance_id=?",
                        UUID.class,
                        event.instanceId());

        var holder = new TransactionTemplate(transactions);
        var contender = new TransactionTemplate(transactions);
        contender.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        holder.executeWithoutResult(
                state -> {
                    // 嵌入库的测试夹具缺省未加载部署角色的 wf 通用权限。
                    // 仅本次事务补可变实例的读与锁所需权限，绝不改完成事实的迁移授权。
                    authzJdbc.execute("grant usage on schema wf to eam_app");
                    authzJdbc.execute(
                            "grant select, update (version) on wf.apv_instance to eam_app");
                    authzJdbc.execute("set local role eam_app");
                    assertThat(authzJdbc.queryForObject("select current_user", String.class))
                            .isEqualTo("eam_app");
                    assertThat(
                                    authzJdbc.queryForObject(
                                            """
                    select has_table_privilege(current_user,'wf.apv_completion','SELECT')
                        and has_table_privilege(current_user,'wf.apv_completion','INSERT')
                        and not has_any_column_privilege(current_user,'wf.apv_completion','UPDATE')
                        and not has_table_privilege(current_user,'wf.apv_completion','DELETE,TRUNCATE')
                    """,
                                            Boolean.class))
                            .isTrue();

                    var receipt = proofs.prove(event).orElseThrow();
                    assertThat(receipt.completionId()).isEqualTo(completionId);
                    // 第二个 JDBC 事务用真实 PG 锁冲突判定，而非 sleep 或并发时序猜测。
                    assertThatThrownBy(
                                    () ->
                                            contender.executeWithoutResult(
                                                    ignored ->
                                                            authzJdbc.queryForObject(
                                                                    "select id from wf.apv_instance where id=? for update nowait",
                                                                    UUID.class,
                                                                    event.instanceId())))
                            .isInstanceOf(DataAccessException.class)
                            .hasRootCauseInstanceOf(SQLException.class)
                            .satisfies(
                                    error ->
                                            assertThat(
                                                            ((SQLException)
                                                                            ((DataAccessException)
                                                                                            error)
                                                                                    .getRootCause())
                                                                    .getSQLState())
                                                    .isEqualTo("55P03"));
                    receipt.verify();
                    state.setRollbackOnly();
                });
        assertThat(completed(event.instanceId())).isEqualTo(event);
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

    @Test
    @DisplayName("AC-ASSET-007 申请人撤回非报废申请退草稿，原审批可追溯，旧回调不覆盖重提")
    void withdrawalOfPendingChange() throws Exception {
        UUID id = draftChange("SEAL");
        submit(id);
        UUID old = instance(id);
        var before = equipmentSnapshot(id);
        mockMvc.perform(
                        post("/api/v1/approval/instances/{id}/actions/withdraw", old)
                                .session(approver)
                                .with(csrf()))
                .andExpect(status().isNotFound());
        assertThat(instanceStatus(id)).isEqualTo("RUNNING");
        mockMvc.perform(
                        post("/api/v1/approval/instances/{id}/actions/withdraw", old)
                                .session(author)
                                .with(csrf()))
                .andExpect(status().isOk());
        assertThat(instanceStatus(id)).isEqualTo("WITHDRAWN");
        var event = completed(old);
        assertThat(event.lastOpinion()).isEqualTo("申请人撤回");
        await().atMost(Duration.ofSeconds(10))
                .untilAsserted(() -> assertThat(changeStatus(id)).isEqualTo("DRAFT"));
        direct(event);
        mockMvc.perform(get("/api/v1/asset/changes/{id}", id).session(author))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(2))
                .andExpect(jsonPath("$.availableActions[*].code", contains("submit", "cancel")));
        assertThat(
                        authzJdbc.queryForObject(
                                "select reason from asset.equipment_change where id=?",
                                String.class,
                                id))
                .isEqualTo("申请原原因");
        mockMvc.perform(
                        post("/api/v1/asset/changes/{id}/actions/submit", id)
                                .session(author)
                                .with(csrf())
                                .contentType("application/json")
                                .content("{\"version\":2}"))
                .andExpect(status().isOk());
        assertThat(instance(id)).isNotEqualTo(old);
        direct(event);
        assertThat(changeStatus(id)).isEqualTo("PENDING_APPROVAL");
        assertThat(completed(old)).isEqualTo(event);
        assertThat(equipmentSnapshot(id)).isEqualTo(before);
    }

    private String equipmentSnapshot(UUID change) {
        return authzJdbc.queryForObject(
                "select jsonb_build_array(to_jsonb(e),(select jsonb_agg(h order by h.id) from asset.install_hist h where h.equipment_id=e.id))::text from asset.equipment e join asset.equipment_change c on c.equipment_id=e.id where c.id=?",
                String.class,
                change);
    }

    @Test
    @DisplayName("AC-ASSET-007 非报废撤回不能覆盖已有执行时间的异常申请")
    void withdrawalCannotReopenExecutedChange() throws Exception {
        UUID id = draftChange("SEAL");
        submit(id);
        UUID old = instance(id);
        authzJdbc.update("update asset.equipment_change set executed_at=updated_at where id=?", id);
        mockMvc.perform(
                        post("/api/v1/approval/instances/{id}/actions/withdraw", old)
                                .session(author)
                                .with(csrf()))
                .andExpect(status().isOk());
        direct(completed(old));
        assertThat(changeStatus(id)).isEqualTo("PENDING_APPROVAL");
    }

    @Test
    @DisplayName("AC-ASSET-007 AC-APV-005 重提保留原业务版与原审批历史，新实例重算当前流程和办理人")
    void resubmissionUsesCurrentFlow() throws Exception {
        for (String permission : List.of("sys:flow:view", "sys:flow:edit", "sys:flow:publish"))
            grantUserPermission(users.approverUserId(), permission);
        var manager = login(users.approverUsername(), users.approverPassword());
        UUID id = draftChange("SEAL");
        String rule = "select rule_versions::text from asset.equipment_change where id=?";
        String pinned = authzJdbc.queryForObject(rule, String.class, id);
        submit(id);
        UUID old = instance(id);
        String flow = "select flow_version_id from wf.apv_instance where id=?";
        UUID previous = authzJdbc.queryForObject(flow, UUID.class, old);
        returnToApplicant(pendingTask());
        await().atMost(Duration.ofSeconds(10))
                .untilAsserted(() -> assertThat(changeStatus(id)).isEqualTo("DRAFT"));
        var returned = completed(old);
        var code = instanceFlowCode(id);
        var original = flowDefinition(manager, code);
        var replacement = createDemoUsers().approverUserId();
        var def = original.deepCopy();
        var user = objectMapper.createObjectNode().put("type", "USERS");
        user.putArray("userIds").add(replacement.toString());
        ((tools.jackson.databind.node.ObjectNode) def.path("nodes").get(0))
                .set("approvers", objectMapper.createArrayNode().add(user));
        try {
            authzJdbc.update("update wf.apv_flow set enabled=false where flow_code=?", code);
            mockMvc.perform(
                            post("/api/v1/asset/changes/{id}/actions/submit", id)
                                    .session(author)
                                    .with(csrf())
                                    .contentType("application/json")
                                    .content("{\"version\":2}"))
                    .andExpect(status().isUnprocessableEntity())
                    .andExpect(jsonPath("$.code").value("APV-001"));
            assertThat(changeStatus(id)).isEqualTo("DRAFT");
            assertThat(instance(id)).isEqualTo(old);
        } finally {
            authzJdbc.update("update wf.apv_flow set enabled=true where flow_code=?", code);
        }
        publishFlow(manager, def);
        try {
            UUID published =
                    authzJdbc.queryForObject(
                            "select current_version_id from wf.apv_flow where flow_code=?",
                            UUID.class,
                            code);
            assertThat(published).isNotEqualTo(previous);
            mockMvc.perform(
                            post("/api/v1/asset/changes/{id}/actions/submit", id)
                                    .session(author)
                                    .with(csrf())
                                    .contentType("application/json")
                                    .content("{\"version\":2}"))
                    .andExpect(status().isOk());
            UUID next = instance(id);
            assertThat(next).isNotEqualTo(old);
            assertThat(authzJdbc.queryForObject(flow, UUID.class, next)).isEqualTo(published);
            assertThat(authzJdbc.queryForObject(flow, UUID.class, old)).isEqualTo(previous);
            assertThat(authzJdbc.queryForObject(rule, String.class, id)).isEqualTo(pinned);
            assertThat(completed(old)).isEqualTo(returned);
            assertThat(
                            authzJdbc.queryForList(
                                    "select assignee_user_id from wf.apv_task where instance_id=? and status='PENDING'",
                                    UUID.class,
                                    next))
                    .containsExactly(replacement);
        } finally {
            publishFlow(manager, original);
        }
    }
}
