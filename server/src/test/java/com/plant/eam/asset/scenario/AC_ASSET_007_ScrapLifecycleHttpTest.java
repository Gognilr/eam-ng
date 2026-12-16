package com.plant.eam.asset.scenario;

import static org.assertj.core.api.Assertions.*;
import static org.awaitility.Awaitility.await;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.plant.eam.authz.support.AuthzScenarioSupport;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.support.DemoIntegrationTest;
import com.plant.eam.support.DemoScenarioSupport.DemoUsers;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.core.context.SecurityContextHolder;

@DemoIntegrationTest
@DisplayName("AC-ASSET-007 Q-584/585报废完整链与后台恢复授权")
class AC_ASSET_007_ScrapLifecycleHttpTest extends AuthzScenarioSupport {
    static final AtomicInteger codes = new AtomicInteger(7900000);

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
        authzJdbc.update(
                "insert into sys.cfg_param(code,module_code,name,value_type,value,description) values('asset.change.restore-actor-id','asset','报废恢复责任账号','STRING',?,'验收显式配置') on conflict(code) do update set value=excluded.value,version=sys.cfg_param.version+1",
                users.approverUserId().toString());
        authzJdbc.update(
                "insert into sys.auth_permission(code,module_code,name,perm_type,sort) values('asset:change:restore','asset','报废恢复','ACTION',15) on conflict(code) do nothing");
        grantUserPermission(users.approverUserId(), "asset:change:restore");
        grantUserPermission(users.authorUserId(), "asset:change:execute");
        scopeRule("WRITE", "EQUIPMENT", "D-A");
        UUID backendRole =
                authzJdbc.queryForObject(
                        "select r.role_id from sys.iam_user u join sys.org_person_post pp on pp.person_id=u.person_id join sys.auth_post_role r on r.post_id=pp.post_id where u.id=? limit 1",
                        UUID.class,
                        users.approverUserId());
        authzJdbc.update(
                "insert into sys.auth_scope_rule(role_id,access,doc_types,org_scope,specialty_scope,domain_scope) values(?,'WRITE',ARRAY['EQUIPMENT','EQUIP_CHANGE']::varchar(40)[],'ALL','ALL','ALL')",
                backendRole);
        authzJdbc.update("update sys.auth_version set version=version+1 where id=1");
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

    UUID createScrap(UUID equipment) throws Exception {
        authzJdbc.update(
                "insert into sys.cfg_number_rule(code,name,segments,enabled) values('EQUIP_CHANGE','设备变动',cast(? as jsonb),true) on conflict(code) do nothing",
                "[{\"type\":\"TEXT\",\"value\":\"SC-\"},{\"type\":\"SEQ\",\"width\":6,\"reset\":\"YEAR\"}]");
        var response =
                mockMvc.perform(
                                post("/api/v1/asset/changes")
                                        .session(author)
                                        .with(csrf())
                                        .contentType("application/json")
                                        .content(
                                                objectMapper.writeValueAsString(
                                                        Map.of(
                                                                "changeType",
                                                                "SCRAP",
                                                                "equipmentId",
                                                                equipment,
                                                                "reason",
                                                                "报废完整链验收"))))
                        .andExpect(status().isCreated())
                        .andReturn();
        return UUID.fromString(
                objectMapper
                        .readTree(response.getResponse().getContentAsString())
                        .path("id")
                        .asText());
    }

    String equipmentStatus(UUID equipment) {
        return authzJdbc.queryForObject(
                "select use_status from asset.equipment where id=?", String.class, equipment);
    }

    long version(UUID change) {
        return authzJdbc.queryForObject(
                "select version from asset.equipment_change where id=?", Long.class, change);
    }

    void approveAll(UUID change) throws Exception {
        for (int i = 0; i < 4; i++) {
            await().atMost(Duration.ofSeconds(10))
                    .untilAsserted(() -> assertThat(pendingTask()).isNotNull());
            approve(approver, pendingTask());
        }
        await().atMost(Duration.ofSeconds(15))
                .untilAsserted(() -> assertThat(changeStatus(change)).isEqualTo("APPROVED"));
    }

    org.springframework.test.web.servlet.ResultActions action(
            UUID id, String name, Map<String, Object> body) throws Exception {
        return mockMvc.perform(
                post("/api/v1/asset/changes/{id}/actions/{action}", id, name)
                        .session(author)
                        .with(csrf())
                        .contentType("application/json")
                        .content(objectMapper.writeValueAsString(body)));
    }

    @Test
    @DisplayName("AC-ASSET-007 SCRAP真实创建提交置待报废，真实审批驳回恢复原状态且后台责任主体可审计")
    void rejectsAndRestores() throws Exception {
        UUID eq = equipment(), id = createScrap(eq);
        submit(id);
        assertThat(equipmentStatus(eq)).isEqualTo("PENDING_SCRAP");
        reject(pendingTask());
        await().atMost(Duration.ofSeconds(15))
                .untilAsserted(() -> assertThat(changeStatus(id)).isEqualTo("REJECTED"));
        assertThat(equipmentStatus(eq)).isEqualTo("STANDBY");
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from asset.scrap_execution where change_id=? and actor_id=?",
                                Long.class,
                                id,
                                users.approverUserId()))
                .isEqualTo(1);
    }

    @Test
    @DisplayName("AC-ASSET-007 SCRAP逐节点真实批准后执行报废拆下，位号档案及设备tag_no历史值保留")
    void approvesAndScrapsInstalled() throws Exception {
        UUID eq = equipment(), loc = UUID.randomUUID();
        authzJdbc.update(
                "insert into asset.location(id,path,depth,node_type,code,name,tag_no,status,owner_org_id,effective_owner_org_id) values(?,?,1,'TAG',?,'报废位号','SC-TAG','ACTIVE',?,?)",
                loc,
                "/" + loc + "/",
                loc.toString().substring(0, 16),
                users.authorOrgId(),
                users.authorOrgId());
        authzJdbc.update(
                "update asset.equipment set location_id=?,tag_no='SC-TAG' where id=?", loc, eq);
        authzJdbc.update(
                "insert into asset.install_hist(equipment_id,location_id,installed_at,install_source) values(?,?,?,cast('{}' as jsonb))",
                eq,
                loc,
                java.time.OffsetDateTime.now(clock).minusDays(1));
        UUID id = createScrap(eq);
        submit(id);
        approveAll(id);
        assertThat(equipmentStatus(eq)).isEqualTo("PENDING_SCRAP");
        action(
                        id,
                        "execute",
                        Map.of(
                                "version",
                                version(id),
                                "executedAt",
                                java.time.OffsetDateTime.now(clock)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DONE"));
        assertThat(equipmentStatus(eq)).isEqualTo("SCRAPPED");
        var row =
                authzJdbc.queryForMap(
                        "select location_id,unit_id,tag_no,owner_org_id from asset.equipment where id=?",
                        eq);
        assertThat(row.get("location_id")).isNull();
        assertThat(row.get("unit_id")).isNull();
        assertThat(row.get("tag_no")).isEqualTo("SC-TAG");
        assertThat(row.get("owner_org_id")).isEqualTo(users.authorOrgId());
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from asset.location where id=?", Long.class, loc))
                .isEqualTo(1);
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from asset.install_hist where equipment_id=? and removed_at is not null",
                                Long.class,
                                eq))
                .isEqualTo(1);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(
            strings = {"RUNNING", "STANDBY", "UNDER_REPAIR", "OUTSOURCED", "IDLE", "SEALED"})
    @DisplayName("AC-ASSET-007 六种报废原状态提交后真实退回恢复，同一草稿可按新提交版本重提")
    void returnsAndResubmits(String original) throws Exception {
        UUID eq = equipment();
        authzJdbc.update("update asset.equipment set use_status=? where id=?", original, eq);
        UUID id = createScrap(eq);
        submit(id);
        returnToApplicant(pendingTask());
        await().atMost(Duration.ofSeconds(15))
                .untilAsserted(() -> assertThat(changeStatus(id)).isEqualTo("DRAFT"));
        assertThat(equipmentStatus(eq)).isEqualTo(original);
        action(id, "submit", Map.of("version", version(id))).andExpect(status().isOk());
        assertThat(equipmentStatus(eq)).isEqualTo("PENDING_SCRAP");
    }

    @Test
    @DisplayName("AC-ASSET-007 真实撤回恢复原状态回草稿，草稿撤销不重复写设备")
    void withdrawsAndCancelsDraft() throws Exception {
        UUID eq = equipment(), id = createScrap(eq);
        submit(id);
        UUID instance = instance(id);
        mockMvc.perform(
                        post("/api/v1/approval/instances/{id}/actions/withdraw", instance)
                                .session(author)
                                .with(csrf()))
                .andExpect(status().isOk());
        await().atMost(Duration.ofSeconds(15))
                .untilAsserted(() -> assertThat(changeStatus(id)).isEqualTo("DRAFT"));
        assertThat(equipmentStatus(eq)).isEqualTo("STANDBY");
        long v = equipmentVersion(eq);
        mockMvc.perform(get("/api/v1/lifecycle/todos").session(author).param("limit", "10"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.docType == 'EQUIP_CHANGE')]").isEmpty());
        mockMvc.perform(get("/api/v1/lifecycle/todos/count").session(author))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$['asset.change.returned']").value(0));
        action(id, "cancel", Map.of("version", version(id), "reason", "撤销草稿"))
                .andExpect(status().isOk());
        assertThat(equipmentVersion(eq)).isEqualTo(v);
    }

    @Test
    @DisplayName("AC-ASSET-007 已批准撤销在线恢复，设备WRITE撤权及漂移均拒绝且不改设备")
    void cancelsApprovedWithDriftProtection() throws Exception {
        UUID eq = equipment(), id = createScrap(eq);
        submit(id);
        approveAll(id);
        authzJdbc.update("update asset.equipment set use_status='IDLE' where id=?", eq);
        action(id, "cancel", Map.of("version", version(id), "reason", "批准撤销"))
                .andExpect(status().isConflict());
        assertThat(changeStatus(id)).isEqualTo("APPROVED");
        assertThat(equipmentStatus(eq)).isEqualTo("IDLE");
        authzJdbc.update("update asset.equipment set use_status='PENDING_SCRAP' where id=?", eq);
        action(id, "cancel", Map.of("version", version(id), "reason", "批准撤销"))
                .andExpect(status().isOk());
        assertThat(equipmentStatus(eq)).isEqualTo("STANDBY");
    }

    @Test
    @DisplayName("AC-ASSET-007 未安装设备报废不造拆卸，执行时间资格及HTTP版本独立核验")
    void scrapsUninstalledAndRejectsInvalidTime() throws Exception {
        UUID eq = equipment(), id = createScrap(eq);
        submit(id);
        approveAll(id);
        var now = java.time.OffsetDateTime.now(clock);
        action(id, "execute", Map.of("version", version(id), "executedAt", now.plusDays(1)))
                .andExpect(status().isConflict());
        action(id, "execute", Map.of("version", version(id), "executedAt", now.minusDays(1)))
                .andExpect(status().isConflict());
        action(id, "execute", Map.of("version", version(id) - 1, "executedAt", now))
                .andExpect(status().isConflict());
        action(id, "execute", Map.of("version", version(id), "executedAt", now))
                .andExpect(status().isOk());
        assertThat(equipmentStatus(eq)).isEqualTo("SCRAPPED");
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from asset.install_hist where equipment_id=?",
                                Long.class,
                                eq))
                .isZero();
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from asset.equipment_event where equipment_id=? and event_type='REMOVE'",
                                Long.class,
                                eq))
                .isZero();
        action(id, "execute", Map.of("version", version(id), "executedAt", now))
                .andExpect(status().isConflict());
    }

    @Test
    @DisplayName("AC-ASSET-007 重复报废、草稿快照漂移和未配置恢复身份拒绝提交，源审批事务也回滚")
    void refusesIneligibleOrUnrecoverableSubmission() throws Exception {
        UUID eq = equipment(), id = createScrap(eq), other = createScrap(eq);
        authzJdbc.update(
                "update sys.cfg_param set value='' where code='asset.change.restore-actor-id'");
        action(id, "submit", Map.of("version", 0)).andExpect(status().is4xxClientError());
        assertThat(changeStatus(id)).isEqualTo("DRAFT");
        assertThat(equipmentStatus(eq)).isEqualTo("STANDBY");
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from wf.apv_instance where doc_id=?",
                                Long.class,
                                id))
                .isZero();
        configureActor();
        submit(id);
        action(other, "submit", Map.of("version", 0)).andExpect(status().isConflict());
        assertThat(changeStatus(other)).isEqualTo("DRAFT");
    }

    @org.springframework.beans.factory.annotation.Autowired
    org.springframework.modulith.events.FailedEventPublications failedPublications;

    @org.springframework.beans.factory.annotation.Autowired
    com.plant.eam.asset.app.EquipmentChangeApprovalListener callback;

    @org.springframework.beans.factory.annotation.Autowired
    org.springframework.transaction.PlatformTransactionManager transactions;

    @org.springframework.beans.factory.annotation.Autowired
    com.plant.eam.iam.api.BackgroundActorApi backgroundActors;

    UUID instance(UUID id) {
        return authzJdbc.queryForObject(
                "select instance_id from asset.equipment_change_approval where change_id=? order by source_version desc limit 1",
                UUID.class,
                id);
    }

    long equipmentVersion(UUID id) {
        return authzJdbc.queryForObject(
                "select version from asset.equipment where id=?", Long.class, id);
    }

    void configureActor() {
        authzJdbc.update(
                "update sys.cfg_param set value=?,version=version+1 where code='asset.change.restore-actor-id'",
                users.approverUserId().toString());
    }

    Map<String, Object> publication(UUID id) {
        return authzJdbc.queryForMap(
                "select id,status,completion_date,serialized_event from sys.event_publication where listener_id like '%EquipmentChangeApprovalListener%' and cast(serialized_event as jsonb)->>'docId'=?",
                id.toString());
    }

    UUID failedRejection(UUID eq) throws Exception {
        UUID id = createScrap(eq);
        submit(id);
        authzJdbc.update(
                "update sys.cfg_param set value='' where code='asset.change.restore-actor-id'");
        reject(pendingTask());
        await().atMost(Duration.ofSeconds(15))
                .untilAsserted(() -> assertThat(publication(id).get("status")).isEqualTo("FAILED"));
        assertThat(changeStatus(id)).isEqualTo("PENDING_APPROVAL");
        assertThat(equipmentStatus(eq)).isEqualTo("PENDING_SCRAP");
        assertThat(publication(id).get("completion_date")).isNull();
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from asset.scrap_execution where change_id=?",
                                Long.class,
                                id))
                .isZero();
        return id;
    }

    @Test
    @DisplayName("AC-ASSET-007 真实审批完成后后台缺配置消费失败不标成功，恢复配置后持久事件重投成功且重复不重写")
    void retriesRealFailedPublication() throws Exception {
        UUID eq = equipment(), id = failedRejection(eq);
        var failed = publication(id);
        UUID publicationId = (UUID) failed.get("id");
        configureActor();
        SecurityContextHolder.clearContext();
        failedPublications.resubmit(
                org.springframework.modulith.events.ResubmissionOptions.defaults()
                        .withMinAge(Duration.ZERO)
                        .withFilter(p -> p.getIdentifier().equals(publicationId)));
        await().atMost(Duration.ofSeconds(15))
                .untilAsserted(
                        () -> assertThat(publication(id).get("status")).isEqualTo("COMPLETED"));
        assertThat(changeStatus(id)).isEqualTo("REJECTED");
        assertThat(equipmentStatus(eq)).isEqualTo("STANDBY");
        assertThat(publication(id).get("serialized_event"))
                .isEqualTo(failed.get("serialized_event"));
        var event =
                objectMapper.readValue(
                        failed.get("serialized_event").toString(),
                        com.plant.eam.approval.api.ApprovalCompleted.class);
        var target =
                org.springframework.test.util.AopTestUtils
                        .<com.plant.eam.asset.app.EquipmentChangeApprovalListener>
                                getUltimateTargetObject(callback);
        long v = equipmentVersion(eq);
        new org.springframework.transaction.support.TransactionTemplate(transactions)
                .executeWithoutResult(tx -> target.onApprovalCompleted(event));
        assertThat(equipmentVersion(eq)).isEqualTo(v);
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from asset.scrap_execution where change_id=?",
                                Long.class,
                                id))
                .isEqualTo(1);
    }

    @Test
    @DisplayName("AC-ASSET-007 后台已实际恢复且写申请/来源/审计后身份配置范围绑定设备及恢复依据晚变均拒绝提交并完整回滚")
    void rollsBackLateMutationsAfterActualRecovery() throws Exception {
        UUID eq = equipment(), id = failedRejection(eq);
        configureActor();
        SecurityContextHolder.clearContext();
        var event =
                objectMapper.readValue(
                        publication(id).get("serialized_event").toString(),
                        com.plant.eam.approval.api.ApprovalCompleted.class);
        var target =
                org.springframework.test.util.AopTestUtils
                        .<com.plant.eam.asset.app.EquipmentChangeApprovalListener>
                                getUltimateTargetObject(callback);
        var tx = new org.springframework.transaction.support.TransactionTemplate(transactions);
        String equipmentBefore =
                authzJdbc.queryForObject(
                        "select to_jsonb(e)::text from asset.equipment e where id=?",
                        String.class,
                        eq);
        String changeBefore =
                authzJdbc.queryForObject(
                        "select to_jsonb(c)::text from asset.equipment_change c where id=?",
                        String.class,
                        id);
        long audits =
                authzJdbc.queryForObject(
                        "select count(*) from sys.aud_log where doc_id in (?,?)",
                        Long.class,
                        id,
                        eq);
        List<Runnable> mutations =
                List.of(
                        () ->
                                authzJdbc.update(
                                        "update sys.cfg_param set value='' where code='asset.change.restore-actor-id'"),
                        () ->
                                authzJdbc.update(
                                        "update sys.iam_user set status='DISABLED' where id=?",
                                        users.approverUserId()),
                        () -> {
                            authzJdbc.update(
                                    "delete from sys.auth_role_permission where permission_code='asset:change:restore'");
                            authzJdbc.update(
                                    "update sys.auth_version set version=version+1 where id=1");
                        },
                        () -> {
                            authzJdbc.update(
                                    "update sys.auth_scope_rule set enabled=false where role_id in (select role_id from sys.auth_post_role where post_id in (select pp.post_id from sys.org_person_post pp join sys.iam_user u on u.person_id=pp.person_id where u.id=?))",
                                    users.approverUserId());
                            authzJdbc.update(
                                    "update sys.auth_version set version=version+1 where id=1");
                        },
                        () ->
                                authzJdbc.update(
                                        "update asset.equipment_change_approval set instance_id=? where change_id=?",
                                        UUID.randomUUID(),
                                        id),
                        () ->
                                authzJdbc.update(
                                        "update asset.equipment set tech_status='BAD' where id=?",
                                        eq),
                        () ->
                                authzJdbc.update(
                                        "update asset.scrap_claim set equipment_snapshot=equipment_snapshot || cast('{\"use_status\":\"IDLE\"}' as jsonb) where change_id=?",
                                        id),
                        () ->
                                authzJdbc.update(
                                        "update asset.equipment_change_action set payload=cast('{}' as jsonb) where change_id=? and action_code='RESTORE'",
                                        id),
                        () ->
                                authzJdbc.update(
                                        "update wf.apv_completion set last_opinion='晚变' where instance_id=?",
                                        event.instanceId()));
        for (Runnable mutation : mutations) {
            var reached = new java.util.concurrent.atomic.AtomicBoolean();
            assertThatThrownBy(
                            () ->
                                    tx.executeWithoutResult(
                                            state -> {
                                                target.onApprovalCompleted(event);
                                                assertThat(changeStatus(id)).isEqualTo("REJECTED");
                                                assertThat(equipmentStatus(eq))
                                                        .isEqualTo("STANDBY");
                                                assertThat(
                                                                authzJdbc.queryForObject(
                                                                        "select count(*) from asset.scrap_execution where change_id=?",
                                                                        Long.class,
                                                                        id))
                                                        .isEqualTo(1);
                                                assertThat(
                                                                authzJdbc.queryForObject(
                                                                        "select count(*) from sys.aud_log where doc_id in (?,?)",
                                                                        Long.class,
                                                                        id,
                                                                        eq))
                                                        .isGreaterThan(audits);
                                                reached.set(true);
                                                mutation.run();
                                            }))
                    .isInstanceOf(com.plant.eam.common.api.BizException.class);
            assertThat(reached).isTrue();
            assertThat(
                            authzJdbc.queryForObject(
                                    "select to_jsonb(e)::text from asset.equipment e where id=?",
                                    String.class,
                                    eq))
                    .isEqualTo(equipmentBefore);
            assertThat(
                            authzJdbc.queryForObject(
                                    "select to_jsonb(c)::text from asset.equipment_change c where id=?",
                                    String.class,
                                    id))
                    .isEqualTo(changeBefore);
            assertThat(
                            authzJdbc.queryForObject(
                                    "select count(*) from sys.aud_log where doc_id in (?,?)",
                                    Long.class,
                                    id,
                                    eq))
                    .isEqualTo(audits);
            assertThat(
                            authzJdbc.queryForObject(
                                    "select count(*) from asset.scrap_execution where change_id=?",
                                    Long.class,
                                    id))
                    .isZero();
        }
    }

    @org.springframework.beans.factory.annotation.Autowired
    com.plant.eam.asset.api.EquipmentInstallationWriteApi installationWrites;

    @org.springframework.beans.factory.annotation.Autowired
    com.plant.eam.asset.app.EquipmentChangeApplyService changes;

    void authenticate() {
        SecurityContextHolder.setContext(
                (org.springframework.security.core.context.SecurityContext)
                        author.getAttribute("SPRING_SECURITY_CONTEXT"));
    }

    @Test
    @DisplayName("AC-ASSET-007 报废执行同实例跨事务回放幂等，运行角色只追加动作事实时异载荷仍409")
    void replaysActualScrapSourceWithoutRewriting() throws Exception {
        UUID eq = equipment(), id = createScrap(eq);
        submit(id);
        approveAll(id);
        var at = java.time.OffsetDateTime.now(clock);
        action(id, "execute", Map.of("version", version(id), "executedAt", at))
                .andExpect(status().isOk());
        var stored =
                authzJdbc.queryForMap(
                        "select id,payload::text from asset.equipment_change_action where change_id=? and action_code='SCRAP_EXECUTE'",
                        id);
        var payload = objectMapper.readTree(stored.get("payload").toString());
        var request =
                new com.plant.eam.asset.spi.EquipmentBusinessSourceProvider.Request(
                        "EQUIP_CHANGE",
                        id,
                        (UUID) stored.get("id"),
                        eq,
                        com.plant.eam.asset.spi.EquipmentBusinessSourceProvider.WriteKind.SCRAP,
                        payload);
        var tx = new org.springframework.transaction.support.TransactionTemplate(transactions);
        authenticate();
        long v = equipmentVersion(eq),
                audits =
                        authzJdbc.queryForObject(
                                "select count(*) from sys.aud_log where doc_id=?", Long.class, eq);
        assertThat(tx.execute(state -> installationWrites.execute(request)).replayed()).isTrue();
        assertThat(equipmentVersion(eq)).isEqualTo(v);
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.aud_log where doc_id=?", Long.class, eq))
                .isEqualTo(audits);
        var changed = (tools.jackson.databind.node.ObjectNode) payload.deepCopy();
        changed.put("executedAt", at.minusDays(1).toInstant().toString());
        var other =
                new com.plant.eam.asset.spi.EquipmentBusinessSourceProvider.Request(
                        "EQUIP_CHANGE",
                        id,
                        (UUID) stored.get("id"),
                        eq,
                        com.plant.eam.asset.spi.EquipmentBusinessSourceProvider.WriteKind.SCRAP,
                        changed);
        // 用真实迁移权限读取同一动作，须能判定载荷冲突，而非因行锁要求 UPDATE 而失败。
        assertThatThrownBy(
                        () ->
                                tx.execute(
                                        state -> {
                                            useAppendOnlyActionRole();
                                            return installationWrites.execute(other);
                                        }))
                .isInstanceOfSatisfying(
                        BizException.class,
                        error -> {
                            assertThat(error.status().value()).isEqualTo(409);
                            assertThat(error.code())
                                    .isEqualTo(CommonErrors.VERSION_CONFLICT.code());
                        });
    }

    private void useAppendOnlyActionRole() {
        authzJdbc.execute("set local role eam_app");
        assertThat(
                        authzJdbc.queryForObject(
                                """
                select current_user = 'eam_app'
                    and has_table_privilege(current_user,'asset.equipment_change_action','SELECT')
                    and has_table_privilege(current_user,'asset.equipment_change_action','INSERT')
                    and not has_any_column_privilege(current_user,'asset.equipment_change_action','UPDATE')
                    and not has_table_privilege(current_user,'asset.equipment_change_action','DELETE,TRUNCATE')
                """,
                                Boolean.class))
                .isTrue();
    }

    @Test
    @DisplayName("AC-ASSET-007 已真实报废并返回DONE后篡改设备安装绑定来源或占用拒绝提交，完整写入回滚")
    void rollsBackAfterExecuteReturned() throws Exception {
        UUID eq = equipment(), loc = UUID.randomUUID();
        authzJdbc.update(
                "insert into asset.location(id,path,depth,node_type,code,name,tag_no,status,owner_org_id,effective_owner_org_id) values(?,?,1,'TAG',?,'回滚位号','RB-TAG','ACTIVE',?,?)",
                loc,
                "/" + loc + "/",
                loc.toString().substring(0, 16),
                users.authorOrgId(),
                users.authorOrgId());
        authzJdbc.update(
                "update asset.equipment set location_id=?,tag_no='RB-TAG' where id=?", loc, eq);
        authzJdbc.update(
                "insert into asset.install_hist(equipment_id,location_id,installed_at,install_source) values(?,?,?,cast('{}' as jsonb))",
                eq,
                loc,
                java.time.OffsetDateTime.now(clock).minusDays(1));
        UUID id = createScrap(eq);
        submit(id);
        approveAll(id);
        authenticate();
        var request = new com.plant.eam.asset.api.EquipmentChangeActionRequest();
        request.setVersion(objectMapper.valueToTree(version(id)));
        request.setExecutedAt(java.time.OffsetDateTime.now(clock));
        var tx = new org.springframework.transaction.support.TransactionTemplate(transactions);
        String before = databaseSnapshot(eq, id, loc);
        List<Runnable> mutations =
                List.of(
                        () ->
                                authzJdbc.update(
                                        "update asset.equipment set tech_status='BAD' where id=?",
                                        eq),
                        () ->
                                authzJdbc.update(
                                        "update asset.install_hist set removed_at=null where equipment_id=?",
                                        eq),
                        () ->
                                authzJdbc.update(
                                        "update asset.location set name='晚变位号' where id=?", loc),
                        () ->
                                authzJdbc.update(
                                        "update asset.equipment_change_approval set gate_code='INVALID' where change_id=?",
                                        id),
                        () ->
                                authzJdbc.update(
                                        "update asset.equipment_change_action set payload=cast('{}' as jsonb) where change_id=? and action_code='SCRAP_EXECUTE'",
                                        id),
                        () ->
                                authzJdbc.update(
                                        "update asset.scrap_claim set released_at=null,release_action_id=null where change_id=?",
                                        id));
        for (var mutate : mutations) {
            var reached = new java.util.concurrent.atomic.AtomicBoolean();
            assertThatThrownBy(
                            () ->
                                    tx.executeWithoutResult(
                                            state -> {
                                                var result = changes.execute(id, request);
                                                assertThat(result.status()).isEqualTo("DONE");
                                                assertThat(equipmentStatus(eq))
                                                        .isEqualTo("SCRAPPED");
                                                assertThat(
                                                                authzJdbc.queryForObject(
                                                                        "select count(*) from asset.install_hist where equipment_id=? and removed_at is not null",
                                                                        Long.class,
                                                                        eq))
                                                        .isEqualTo(1);
                                                assertThat(
                                                                authzJdbc.queryForObject(
                                                                        "select count(*) from asset.business_write_receipt where source_doc_id=? and write_kind='SCRAP'",
                                                                        Long.class,
                                                                        id))
                                                        .isEqualTo(1);
                                                assertThat(
                                                                authzJdbc.queryForObject(
                                                                        "select count(*) from sys.aud_log where doc_id=? and action='asset.change.execute'",
                                                                        Long.class,
                                                                        id))
                                                        .isEqualTo(1);
                                                reached.set(true);
                                                mutate.run();
                                            }))
                    .isInstanceOf(com.plant.eam.common.api.BizException.class);
            assertThat(reached).isTrue();
            assertThat(databaseSnapshot(eq, id, loc)).isEqualTo(before);
        }
    }

    String databaseSnapshot(UUID equipment, UUID change, UUID location) {
        var result = new ArrayList<String>();
        result.add(
                authzJdbc.queryForObject(
                        "select to_jsonb(e)::text from asset.equipment e where id=?",
                        String.class,
                        equipment));
        result.add(
                authzJdbc.queryForObject(
                        "select to_jsonb(c)::text from asset.equipment_change c where id=?",
                        String.class,
                        change));
        result.add(
                authzJdbc.queryForObject(
                        "select coalesce(jsonb_agg(to_jsonb(h) order by id),'[]')::text from asset.install_hist h where equipment_id=?",
                        String.class,
                        equipment));
        result.add(
                authzJdbc.queryForObject(
                        "select coalesce(jsonb_agg(to_jsonb(c) order by id),'[]')::text from asset.scrap_claim c where change_id=?",
                        String.class,
                        change));
        result.add(
                authzJdbc.queryForObject(
                        "select coalesce(jsonb_agg(to_jsonb(a) order by id),'[]')::text from asset.equipment_change_action a where change_id=?",
                        String.class,
                        change));
        result.add(
                authzJdbc.queryForObject(
                        "select coalesce(jsonb_agg(to_jsonb(r) order by id),'[]')::text from asset.business_write_receipt r where source_doc_id=?",
                        String.class,
                        change));
        result.add(
                authzJdbc.queryForObject(
                        "select coalesce(jsonb_agg(to_jsonb(e) order by id),'[]')::text from asset.equipment_event e where equipment_id=?",
                        String.class,
                        equipment));
        result.add(
                authzJdbc.queryForObject(
                        "select count(*)::text from sys.aud_log where doc_id in (?,?)",
                        String.class,
                        equipment,
                        change));
        result.add(
                authzJdbc.queryForObject(
                        "select count(*)::text from sys.lc_state_log where doc_id=?",
                        String.class,
                        change));
        result.add(
                authzJdbc.queryForObject(
                        "select to_jsonb(l)::text from asset.location l where id=?",
                        String.class,
                        location));
        return result.toString();
    }

    @Test
    @DisplayName("AC-ASSET-007 报废执行不接受执行时刻之后仍存在的闭合安装历史，不自动重写历史")
    void refusesFutureClosedInstallationHistory() throws Exception {
        UUID eq = equipment(), loc = UUID.randomUUID();
        authzJdbc.update(
                "insert into asset.location(id,path,depth,node_type,code,name) values(?,?,1,'AREA',?,'历史位置')",
                loc,
                "/" + loc + "/",
                loc.toString().substring(0, 16));
        var now = java.time.OffsetDateTime.now(clock);
        authzJdbc.update(
                "insert into asset.install_hist(equipment_id,location_id,installed_at,removed_at,install_source,remove_source) values(?,?,?,?,cast('{}' as jsonb),cast('{}' as jsonb))",
                eq,
                loc,
                now.plusDays(1),
                now.plusDays(2));
        UUID id = createScrap(eq);
        submit(id);
        approveAll(id);
        action(
                        id,
                        "execute",
                        Map.of(
                                "version",
                                version(id),
                                "executedAt",
                                java.time.OffsetDateTime.now(clock)))
                .andExpect(status().isConflict());
        assertThat(changeStatus(id)).isEqualTo("APPROVED");
        assertThat(equipmentStatus(eq)).isEqualTo("PENDING_SCRAP");
    }

    @Test
    @DisplayName("AC-ASSET-007 IAM后台身份证明只限原真实写事务，无人员SYSTEM账号无证明")
    void backgroundIdentityProofIsTransactionBound() {
        SecurityContextHolder.clearContext();
        var tx = new org.springframework.transaction.support.TransactionTemplate(transactions);
        var proof = tx.execute(state -> backgroundActors.prove(users.approverUserId()));
        assertThat(proof.actorId()).isEqualTo(users.approverUserId());
        assertThatThrownBy(() -> tx.executeWithoutResult(state -> proof.verify()))
                .isInstanceOf(com.plant.eam.common.api.BizException.class);
        var readOnly =
                new org.springframework.transaction.support.TransactionTemplate(transactions);
        readOnly.setReadOnly(true);
        assertThatThrownBy(
                        () ->
                                readOnly.execute(
                                        state -> backgroundActors.prove(users.approverUserId())))
                .isInstanceOf(com.plant.eam.common.api.BizException.class);
        UUID system = UUID.randomUUID();
        authzJdbc.update(
                "insert into sys.iam_user(id,username,user_type,status) values(?,?,'SYSTEM','ACTIVE')",
                system,
                "scrap-" + system);
        assertThatThrownBy(() -> tx.execute(state -> backgroundActors.prove(system)))
                .isInstanceOf(com.plant.eam.common.api.BizException.class);
    }

    @Test
    @DisplayName("AC-ASSET-007 有申请WRITE而无设备WRITE仍404，待报废及报废态均拒绝新提交")
    void refusesMissingEquipmentScopeAndTerminalStates() throws Exception {
        UUID eq = equipment(), id = createScrap(eq);
        authzJdbc.update(
                "update sys.auth_scope_rule set enabled=false where role_id=? and doc_types=ARRAY['EQUIPMENT']::varchar(40)[]",
                role);
        authzJdbc.update("update sys.auth_version set version=version+1 where id=1");
        action(id, "submit", Map.of("version", 0)).andExpect(status().isNotFound());
        assertThat(changeStatus(id)).isEqualTo("DRAFT");
        assertThat(equipmentStatus(eq)).isEqualTo("STANDBY");
        authzJdbc.update("update sys.auth_scope_rule set enabled=true where role_id=?", role);
        authzJdbc.update("update sys.auth_version set version=version+1 where id=1");
        for (String state : List.of("PENDING_SCRAP", "SCRAPPED")) {
            authzJdbc.update("update asset.equipment set use_status=? where id=?", state, eq);
            UUID rejected = createScrap(eq);
            action(rejected, "submit", Map.of("version", 0)).andExpect(status().isConflict());
        }
    }

    @Test
    @DisplayName("AC-ASSET-007 新表运行角色无物理删除及执行记录更新权限，报废动作与回执DDL约束已迁移")
    void persistencePrivileges() {
        for (String privilege : List.of("SELECT", "INSERT", "UPDATE"))
            assertThat(
                            authzJdbc.queryForObject(
                                    "select has_table_privilege('eam_app','asset.scrap_claim',?)",
                                    Boolean.class,
                                    privilege))
                    .isTrue();
        assertThat(
                        authzJdbc.queryForObject(
                                "select has_table_privilege('eam_app','asset.scrap_claim','DELETE') or has_table_privilege('eam_app','asset.scrap_claim','TRUNCATE')",
                                Boolean.class))
                .isFalse();
        assertThat(
                        authzJdbc.queryForObject(
                                "select has_table_privilege('eam_app','asset.scrap_execution','UPDATE') or has_table_privilege('eam_app','asset.scrap_execution','DELETE') or has_table_privilege('eam_app','asset.scrap_execution','TRUNCATE')",
                                Boolean.class))
                .isFalse();
    }
}
