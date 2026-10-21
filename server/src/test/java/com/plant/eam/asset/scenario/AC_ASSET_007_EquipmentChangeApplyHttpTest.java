package com.plant.eam.asset.scenario;

import static org.assertj.core.api.Assertions.*;
import static org.hamcrest.Matchers.contains;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.plant.eam.authz.support.AuthzScenarioSupport;
import com.plant.eam.support.DemoIntegrationTest;
import com.plant.eam.support.DemoScenarioSupport.DemoUsers;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.annotation.*;

@DemoIntegrationTest
@Transactional
@DisplayName("AC-ASSET-007 设备变动申请：创建/提交/撤销/availableActions；提交按规则集选定审批流")
class AC_ASSET_007_EquipmentChangeApplyHttpTest extends AuthzScenarioSupport {
    static final AtomicInteger codes = new AtomicInteger(7300000);

    DemoUsers users;
    UUID role;
    MockHttpSession session;

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    DemoUsers users() throws Exception {
        users = createDemoUsers();
        role = authorRoleId(users);
        authzJdbc.update(
                "insert into sys.cfg_number_rule(code,name,segments,enabled) values('EQUIP_CHANGE','设备变动',cast(? as jsonb),true) on conflict(code) do nothing",
                "[{\"type\":\"TEXT\",\"value\":\"BD-\"},{\"type\":\"DATE\",\"format\":\"yyyy\"},{\"type\":\"TEXT\",\"value\":\"-\"},{\"type\":\"SEQ\",\"width\":4,\"reset\":\"YEAR\"}]");
        return users;
    }

    void grant(String permissionCode) {
        authzJdbc.update(
                "insert into sys.auth_role_permission(role_id,permission_code) values(?,?)",
                role,
                permissionCode);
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

    UUID location() {
        UUID id = UUID.randomUUID();
        authzJdbc.update(
                "insert into asset.location(id,path,depth,node_type,code,name,owner_org_id,effective_owner_org_id) values(?,?,1,'AREA',?,'变动申请位置',?,?)",
                id,
                "/" + id + "/",
                String.format(Locale.ROOT, "LC%07d", codes.incrementAndGet()),
                users.authorOrgId(),
                users.authorOrgId());
        return id;
    }

    UUID equipment(String domain, UUID ownerOrg) {
        return equipment(domain, ownerOrg, null);
    }

    UUID equipment(String domain, UUID ownerOrg, UUID locationId) {
        UUID classification = UUID.randomUUID(), id = UUID.randomUUID();
        authzJdbc.update(
                "insert into asset.equip_class(id,path,level,code,name,specialty_code,domain_code) values(?,?,1,?,'变动申请分类','S-A',?)",
                classification,
                "/" + classification + "/",
                classification.toString(),
                domain);
        authzJdbc.update(
                "insert into asset.equipment(id,equip_code,name,class_id,specialty_code,domain_code,use_status,owner_org_id,location_id) values(?,?,'变动申请设备',?,'S-A',?,'STANDBY',?,?)",
                id,
                String.format(Locale.ROOT, "EQ%07d", codes.incrementAndGet()),
                classification,
                domain,
                ownerOrg,
                locationId);
        return id;
    }

    UUID change(UUID equipmentId, String changeType, String status, String domain, UUID ownerOrg) {
        return authzJdbc.queryForObject(
                "insert into asset.equipment_change(doc_no,status,change_type,equipment_id,equipment_code,equipment_name,owner_org_id,from_owner_org_id,specialty_code,domain_code,reason,status_before,applicant_id,applicant_name,applicant_org_id,version,rule_versions) values(?,?,?,?,'EQ0000001','申请原设备名称',?,?,'S-A',?,'申请原原因','STANDBY',?,'申请原姓名',?,0,jsonb_build_object('ASSET_CHANGE_FLOW',(select v.id from sys.rule_set s join sys.rule_set_version v on v.rule_set_id=s.id where s.type_code='ASSET_CHANGE_FLOW' and v.status='PUBLISHED' limit 1))) returning id",
                UUID.class,
                UUID.randomUUID().toString(),
                status,
                changeType,
                equipmentId,
                ownerOrg,
                ownerOrg,
                domain,
                users.authorUserId(),
                users.authorOrgId());
    }

    String createJson(String changeType, UUID equipment, String extra) {
        return "{\"changeType\":\""
                + changeType
                + "\",\"equipmentId\":\""
                + equipment
                + "\",\"reason\":\"申请原因\""
                + (extra == null ? "" : "," + extra)
                + "}";
    }

    org.springframework.test.web.servlet.ResultActions createChange(String json) throws Exception {
        return mockMvc.perform(
                post("/api/v1/asset/changes")
                        .session(session)
                        .with(csrf())
                        .contentType("application/json")
                        .content(json));
    }

    org.springframework.test.web.servlet.ResultActions action(UUID id, String name, String json)
            throws Exception {
        return mockMvc.perform(
                post("/api/v1/asset/changes/{id}/actions/{name}", id, name)
                        .session(session)
                        .with(csrf())
                        .contentType("application/json")
                        .content(json));
    }

    long versionOf(UUID id) {
        return authzJdbc.queryForObject(
                "select version from asset.equipment_change where id=?", Long.class, id);
    }

    String statusOf(UUID id) {
        return authzJdbc.queryForObject(
                "select status from asset.equipment_change where id=?", String.class, id);
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    @DisplayName("AC-ASSET-007 创建变动申请：快照派生、编号、DRAFT、availableActions、审计")
    void createsChangeOverHttp() throws Exception {
        users();
        grant("asset:change:view");
        grant("asset:change:apply");
        scopeRule("WRITE", "EQUIPMENT", "D-A");
        scopeRule("WRITE", "EQUIP_CHANGE", "D-A");
        UUID ownerOrg = users.authorOrgId();
        UUID fromLocation = location();
        UUID equipment = equipment("D-A", ownerOrg, fromLocation);
        session = login(users.authorUsername(), users.authorPassword());
        UUID toLocation = location();
        var result =
                createChange(
                                createJson(
                                        "TRANSFER",
                                        equipment,
                                        "\"toLocationId\":\""
                                                + toLocation
                                                + "\",\"toOwnerOrgId\":\""
                                                + UUID.randomUUID()
                                                + "\",\"plannedAt\":\"2026-11-01\""))
                        .andExpect(status().isCreated())
                        .andExpect(jsonPath("$.status").value("DRAFT"))
                        .andExpect(jsonPath("$.changeType").value("TRANSFER"))
                        .andExpect(jsonPath("$.equipmentId").value(equipment.toString()))
                        .andExpect(jsonPath("$.equipmentName").value("变动申请设备"))
                        .andExpect(jsonPath("$.ownerOrgId").value(ownerOrg.toString()))
                        .andExpect(jsonPath("$.fromOwnerOrgId").value(ownerOrg.toString()))
                        .andExpect(jsonPath("$.fromLocationId").value(fromLocation.toString()))
                        .andExpect(jsonPath("$.toLocationId").value(toLocation.toString()))
                        .andExpect(jsonPath("$.specialtyCode").value("S-A"))
                        .andExpect(jsonPath("$.domainCode").value("D-A"))
                        .andExpect(jsonPath("$.statusBefore").value("STANDBY"))
                        .andExpect(jsonPath("$.reason").value("申请原因"))
                        .andExpect(jsonPath("$.applicantId").value(users.authorUserId().toString()))
                        .andExpect(jsonPath("$.version").value(0))
                        .andExpect(
                                jsonPath(
                                        "$.availableActions[*].code", contains("submit", "cancel")))
                        .andReturn();
        var body = objectMapper.readTree(result.getResponse().getContentAsString());
        assertThat(body.path("docNo").asString()).matches("BD-[0-9]{4}-[0-9]{4}");
        UUID id = UUID.fromString(body.path("id").asString());
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.aud_log where doc_id=? and action='asset.change.create'",
                                Integer.class,
                                id))
                .isEqualTo(1);
    }

    @Test
    @DisplayName("AC-ASSET-007 创建非法信封：缺body/缺字段/非法类型/未知字段均400且不写")
    void rejectsInvalidEnvelopeOnCreate() throws Exception {
        users();
        grant("asset:change:view");
        grant("asset:change:apply");
        scopeRule("WRITE", "EQUIPMENT", "D-A");
        scopeRule("WRITE", "EQUIP_CHANGE", "D-A");
        UUID equipment = equipment("D-A", users.authorOrgId());
        session = login(users.authorUsername(), users.authorPassword());
        long before =
                authzJdbc.queryForObject(
                        "select count(*) from asset.equipment_change", Integer.class);
        mockMvc.perform(
                        post("/api/v1/asset/changes")
                                .session(session)
                                .with(csrf())
                                .contentType("application/json"))
                .andExpect(status().isBadRequest());
        for (String json :
                List.of(
                        "{}",
                        createJson("FOO", equipment, null),
                        "{\"changeType\":\"TRANSFER\",\"reason\":\"缺设备\"}",
                        "{\"equipmentId\":\"" + equipment + "\",\"reason\":\"缺类型\"}",
                        "{\"changeType\":\"TRANSFER\",\"equipmentId\":\"" + equipment + "\"}",
                        "{\"changeType\":\"TRANSFER\",\"equipmentId\":\""
                                + equipment
                                + "\",\"reason\":\" \"}",
                        "{\"changeType\":\"TRANSFER\",\"equipmentId\":\""
                                + equipment
                                + "\",\"reason\":\"原因\",\"status\":\"APPROVED\"}")) {
            createChange(json).andExpect(status().isBadRequest());
        }
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from asset.equipment_change", Integer.class))
                .isEqualTo(before);
    }

    @Test
    @DisplayName("AC-ASSET-007 创建权限与范围：缺apply 403、设备READ范围外404、设备不存在404")
    void createRespectsPermissionAndScope() throws Exception {
        users();
        grant("asset:change:view");
        scopeRule("WRITE", "EQUIPMENT", "D-A");
        scopeRule("WRITE", "EQUIP_CHANGE", "D-A");
        UUID equipment = equipment("D-A", users.authorOrgId());
        session = login(users.authorUsername(), users.authorPassword());
        createChange(createJson("TRANSFER", equipment, null)).andExpect(status().isForbidden());
        SecurityContextHolder.clearContext();
        // 设备在 D-B：设备 READ 范围（限 D-A）外 → 404
        users();
        grant("asset:change:view");
        grant("asset:change:apply");
        scopeRule("WRITE", "EQUIPMENT", "D-A");
        scopeRule("WRITE", "EQUIP_CHANGE", "D-A");
        UUID foreign = equipment("D-B", users.authorOrgId());
        session = login(users.authorUsername(), users.authorPassword());
        createChange(createJson("TRANSFER", foreign, null)).andExpect(status().isNotFound());
        createChange(createJson("TRANSFER", UUID.randomUUID(), null))
                .andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("AC-ASSET-007 详情availableActions：DRAFT+apply含提交撤销、仅view为空、SCRAP无提交")
    void detailAvailableActionsByStatusAndPermission() throws Exception {
        users();
        grant("asset:change:view");
        grant("asset:change:apply");
        scopeRule("WRITE", "EQUIP_CHANGE", "D-A");
        UUID draft =
                change(
                        equipment("D-A", users.authorOrgId()),
                        "TRANSFER",
                        "DRAFT",
                        "D-A",
                        users.authorOrgId());
        UUID scrap =
                change(
                        equipment("D-A", users.authorOrgId()),
                        "SCRAP",
                        "DRAFT",
                        "D-A",
                        users.authorOrgId());
        session = login(users.authorUsername(), users.authorPassword());
        mockMvc.perform(get("/api/v1/asset/changes/{id}", draft).session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.availableActions[*].code", contains("submit", "cancel")))
                .andExpect(
                        jsonPath("$.availableActions[*].requiresComment", contains(false, true)));
        mockMvc.perform(get("/api/v1/asset/changes/{id}", scrap).session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.availableActions[*].code", contains("cancel")));
        SecurityContextHolder.clearContext();
        users();
        grant("asset:change:view");
        scopeRule("WRITE", "EQUIP_CHANGE", "D-A");
        UUID viewOnly =
                change(
                        equipment("D-A", users.authorOrgId()),
                        "TRANSFER",
                        "DRAFT",
                        "D-A",
                        users.authorOrgId());
        session = login(users.authorUsername(), users.authorPassword());
        mockMvc.perform(get("/api/v1/asset/changes/{id}", viewOnly).session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.availableActions").isEmpty());
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    @DisplayName("AC-ASSET-007 提交非报废申请：DRAFT→PENDING_APPROVAL、启动审批、版本递增、审计")
    void submitsNonScrapChange() throws Exception {
        users();
        grant("asset:change:view");
        grant("asset:change:apply");
        scopeRule("WRITE", "EQUIP_CHANGE", "D-A");
        grantUserPermission(users.approverUserId(), "sys:flow:admin");
        UUID id =
                change(
                        equipment("D-A", users.authorOrgId()),
                        "SEAL",
                        "DRAFT",
                        "D-A",
                        users.authorOrgId());
        session = login(users.authorUsername(), users.authorPassword());
        action(id, "submit", "{\"version\":0}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PENDING_APPROVAL"))
                .andExpect(jsonPath("$.version").value(1))
                .andExpect(jsonPath("$.availableActions").isEmpty());
        assertThat(statusOf(id)).isEqualTo("PENDING_APPROVAL");
        assertThat(versionOf(id)).isEqualTo(1);
        assertThat(pendingTaskId(users.approverUserId())).isNotNull();
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.aud_log where doc_id=? and action='asset.change.submit'",
                                Integer.class,
                                id))
                .isEqualTo(1);
    }

    @Test
    @DisplayName("AC-ASSET-007 提交拒绝：非DRAFT 409(ASSET-029)、过期版本409、范围外404、缺apply 403")
    void rejectsSubmitOnWrongStatusAndStaleVersion() throws Exception {
        users();
        grant("asset:change:view");
        grant("asset:change:apply");
        scopeRule("WRITE", "EQUIP_CHANGE", "D-A");
        UUID pending =
                change(
                        equipment("D-A", users.authorOrgId()),
                        "SEAL",
                        "PENDING_APPROVAL",
                        "D-A",
                        users.authorOrgId());
        UUID draft =
                change(
                        equipment("D-A", users.authorOrgId()),
                        "SEAL",
                        "DRAFT",
                        "D-A",
                        users.authorOrgId());
        UUID foreign =
                change(
                        equipment("D-A", users.authorOrgId()),
                        "SEAL",
                        "DRAFT",
                        "D-B",
                        users.authorOrgId());
        session = login(users.authorUsername(), users.authorPassword());
        action(pending, "submit", "{\"version\":0}")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ASSET-029"));
        action(draft, "submit", "{\"version\":1}").andExpect(status().isConflict());
        action(foreign, "submit", "{\"version\":0}").andExpect(status().isNotFound());
        SecurityContextHolder.clearContext();
        users();
        grant("asset:change:view");
        scopeRule("WRITE", "EQUIP_CHANGE", "D-A");
        UUID noApply =
                change(
                        equipment("D-A", users.authorOrgId()),
                        "SEAL",
                        "DRAFT",
                        "D-A",
                        users.authorOrgId());
        session = login(users.authorUsername(), users.authorPassword());
        action(noApply, "submit", "{\"version\":0}").andExpect(status().isForbidden());
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    @DisplayName("AC-ASSET-007 未配置报废恢复责任账号时仍fail-closed：409(ASSET-030)、状态仍DRAFT、不写审计")
    void rejectsScrapSubmitFailClosed() throws Exception {
        users();
        authzJdbc.update(
                "update sys.cfg_param set value='' where code='asset.change.restore-actor-id'");
        grant("asset:change:view");
        grant("asset:change:apply");
        scopeRule("WRITE", "EQUIP_CHANGE", "D-A");
        UUID id =
                change(
                        equipment("D-A", users.authorOrgId()),
                        "SCRAP",
                        "DRAFT",
                        "D-A",
                        users.authorOrgId());
        session = login(users.authorUsername(), users.authorPassword());
        action(id, "submit", "{\"version\":0}")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ASSET-030"));
        assertThat(statusOf(id)).isEqualTo("DRAFT");
        assertThat(versionOf(id)).isZero();
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.aud_log where doc_id=? and action='asset.change.submit'",
                                Integer.class,
                                id))
                .isZero();
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    @DisplayName("AC-ASSET-007 撤销DRAFT：必填原因、CANCELLED、版本递增、审计")
    void cancelsDraftWithReason() throws Exception {
        users();
        grant("asset:change:view");
        grant("asset:change:apply");
        scopeRule("WRITE", "EQUIP_CHANGE", "D-A");
        UUID id =
                change(
                        equipment("D-A", users.authorOrgId()),
                        "TRANSFER",
                        "DRAFT",
                        "D-A",
                        users.authorOrgId());
        session = login(users.authorUsername(), users.authorPassword());
        action(id, "cancel", "{\"version\":0,\"reason\":\"申请人撤销\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CANCELLED"))
                .andExpect(jsonPath("$.version").value(1))
                .andExpect(jsonPath("$.availableActions").isEmpty());
        assertThat(statusOf(id)).isEqualTo("CANCELLED");
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.aud_log where doc_id=? and action='asset.change.cancel'",
                                Integer.class,
                                id))
                .isEqualTo(1);
    }

    @Test
    @DisplayName("AC-ASSET-007 撤销拒绝：缺/空原因400、非DRAFT/APPROVED 409(ASSET-029)")
    void rejectsCancelWithoutReasonAndWrongStatus() throws Exception {
        users();
        grant("asset:change:view");
        grant("asset:change:apply");
        scopeRule("WRITE", "EQUIP_CHANGE", "D-A");
        UUID draft =
                change(
                        equipment("D-A", users.authorOrgId()),
                        "TRANSFER",
                        "DRAFT",
                        "D-A",
                        users.authorOrgId());
        UUID pending =
                change(
                        equipment("D-A", users.authorOrgId()),
                        "TRANSFER",
                        "PENDING_APPROVAL",
                        "D-A",
                        users.authorOrgId());
        session = login(users.authorUsername(), users.authorPassword());
        action(draft, "cancel", "{\"version\":0}").andExpect(status().isBadRequest());
        action(draft, "cancel", "{\"version\":0,\"reason\":\" \"}")
                .andExpect(status().isBadRequest());
        assertThat(statusOf(draft)).isEqualTo("DRAFT");
        action(pending, "cancel", "{\"version\":0,\"reason\":\"撤销\"}")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ASSET-029"));
    }
}
