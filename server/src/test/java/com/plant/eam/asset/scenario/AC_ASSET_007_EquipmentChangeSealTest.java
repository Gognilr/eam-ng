package com.plant.eam.asset.scenario;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.plant.eam.authz.support.AuthzScenarioSupport;
import com.plant.eam.support.DemoIntegrationTest;
import com.plant.eam.support.DemoScenarioSupport.DemoUsers;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.core.context.SecurityContextHolder;

@DemoIntegrationTest
@DisplayName("AC-ASSET-007 Q580/581封存启封真实来源与状态效果")
class AC_ASSET_007_EquipmentChangeSealTest extends AuthzScenarioSupport {
    static final AtomicInteger codes = new AtomicInteger(7500000);

    DemoUsers users;
    UUID role;
    MockHttpSession session;

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    void users() throws Exception {
        users = createDemoUsers();
        role = authorRoleId(users);
    }

    void grant(String permissionCode) {
        authzJdbc.update(
                "insert into sys.auth_role_permission(role_id,permission_code) values(?,?)",
                role,
                permissionCode);
    }

    void scopeRule(String access, String docType, String domain) {
        authzJdbc.update(
                "insert into"
                        + " sys.auth_scope_rule(id,role_id,access,doc_types,org_scope,specialty_scope,specialty_codes,domain_scope,domain_codes,version)"
                        + " values(?,?,?,ARRAY[?]::varchar(40)[],'ALL','SPECIFIED',ARRAY['S-A']::varchar(32)[],'SPECIFIED',ARRAY[?]::varchar(32)[],0)",
                UUID.randomUUID(),
                role,
                access,
                docType,
                domain);
    }

    UUID equipment(UUID ownerOrg) {
        UUID classification = UUID.randomUUID(), id = UUID.randomUUID();
        authzJdbc.update(
                "insert into asset.equip_class(id,path,level,code,name,specialty_code,domain_code)"
                        + " values(?,?,1,?,'变动申请分类','S-A','D-A')",
                classification,
                "/" + classification + "/",
                classification.toString());
        authzJdbc.update(
                "insert into"
                        + " asset.equipment(id,equip_code,name,class_id,specialty_code,domain_code,use_status,owner_org_id)"
                        + " values(?,?,'变动申请设备',?,'S-A','D-A','STANDBY',?)",
                id,
                String.format(Locale.ROOT, "EQ%07d", codes.incrementAndGet()),
                classification,
                ownerOrg);
        return id;
    }

    UUID change(String status) {
        return authzJdbc.queryForObject(
                "insert into"
                        + " asset.equipment_change(doc_no,status,change_type,equipment_id,equipment_code,equipment_name,owner_org_id,from_owner_org_id,specialty_code,domain_code,reason,status_before,applicant_id,applicant_name,applicant_org_id,version,rule_versions)"
                        + " values(?,?,?,?,'EQ0000001','申请原设备名称',?,?,'S-A','D-A','申请原原因','STANDBY',?,'申请原姓名',?,0,jsonb_build_object('ASSET_CHANGE_FLOW',(select"
                        + " v.id from sys.rule_set s join sys.rule_set_version v on v.rule_set_id=s.id"
                        + " where s.type_code='ASSET_CHANGE_FLOW' and v.status='PUBLISHED' limit 1)))"
                        + " returning id",
                UUID.class,
                UUID.randomUUID().toString(),
                status,
                "SEAL",
                equipment(users.authorOrgId()),
                users.authorOrgId(),
                users.authorOrgId(),
                users.authorUserId(),
                users.authorOrgId());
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

    String statusOf(UUID id) {
        return authzJdbc.queryForObject(
                "select status from asset.equipment_change where id=?", String.class, id);
    }

    long versionOf(UUID id) {
        return authzJdbc.queryForObject(
                "select version from asset.equipment_change where id=?", Long.class, id);
    }

    OffsetDateTime executedAtOf(UUID id) {
        return authzJdbc.queryForObject(
                "select executed_at from asset.equipment_change where id=?",
                OffsetDateTime.class,
                id);
    }

    List<String> transitionsOf(UUID id) {
        return authzJdbc.queryForList(
                "select from_state||'>'||to_state from sys.lc_state_log where"
                        + " doc_type='EQUIP_CHANGE' and doc_id=? order by occurred_at",
                String.class,
                id);
    }

    void authorize(boolean deviceWrite) throws Exception {
        users();
        grant("asset:change:view");
        grant("asset:change:execute");
        scopeRule("WRITE", "EQUIP_CHANGE", "D-A");
        if (deviceWrite) scopeRule("WRITE", "EQUIPMENT", "D-A");
        session = login(users.authorUsername(), users.authorPassword());
    }

    UUID device(UUID id) {
        return authzJdbc.queryForObject(
                "select equipment_id from asset.equipment_change where id=?", UUID.class, id);
    }

    String deviceStatus(UUID id) {
        return authzJdbc.queryForObject(
                "select use_status from asset.equipment where id=?", String.class, device(id));
    }

    long count(String sql, UUID id) {
        return authzJdbc.queryForObject(sql, Long.class, id);
    }

    @Test
    @DisplayName("AC-ASSET-007 封存启封可在设备时间线按变动类型筛选，保留实际执行时刻和状态履历")
    void exposesSealAndUnsealByPerformedChangeType() throws Exception {
        users();
        grant("asset:change:view");
        grant("asset:change:execute");
        grant("asset:equipment:view");
        scopeRule("WRITE", "EQUIP_CHANGE", "D-A");
        scopeRule("WRITE", "EQUIPMENT", "D-A");
        session = login(users.authorUsername(), users.authorPassword());
        for (String kind : List.of("SEAL", "UNSEAL")) {
            UUID id = change("APPROVED");
            UUID equipment = device(id);
            if ("UNSEAL".equals(kind)) {
                authzJdbc.update(
                        "update asset.equipment_change set change_type='UNSEAL',status_before='SEALED',status_after='IDLE' where id=?",
                        id);
                authzJdbc.update(
                        "update asset.equipment set use_status='SEALED' where id=?", equipment);
            }
            var execution = OffsetDateTime.parse("2026-10-21T10:30:12.123456+09:00");
            UUID historical = null;
            if ("SEAL".equals(kind)) {
                historical = UUID.randomUUID();
                authzJdbc.update(
                        "insert into asset.location(id,path,depth,node_type,code,tag_no,name,effective_owner_org_id) values(?,?,1,'TAG',?,?,'已结束的测试位号',?)",
                        historical,
                        "/" + historical + "/",
                        historical.toString().substring(0, 18),
                        "P-" + codes.incrementAndGet(),
                        users.authorOrgId());
                authzJdbc.update(
                        "insert into asset.install_hist(equipment_id,location_id,installed_at,removed_at) values(?,?,?,?)",
                        equipment,
                        historical,
                        execution.minusHours(1),
                        execution.plusHours(1));
            }
            action(
                            id,
                            "execute",
                            objectMapper.writeValueAsString(
                                    Map.of("version", 0, "executedAt", execution)))
                    .andExpect(status().isOk());
            var result =
                    mockMvc.perform(
                                    get("/api/v1/asset/equipments/{id}/timeline", equipment)
                                            .session(session)
                                            .param("eventType", kind))
                            .andExpect(status().isOk())
                            .andExpect(jsonPath("$.total").value(1))
                            .andExpect(jsonPath("$.items[0].eventType").value(kind))
                            .andExpect(jsonPath("$.items[0].sourceDocId").value(id.toString()))
                            .andExpect(jsonPath("$.items[0].sourceDocType").value("EQUIP_CHANGE"))
                            .andReturn();
            var occurred =
                    objectMapper
                            .readTree(result.getResponse().getContentAsByteArray())
                            .path("items")
                            .get(0)
                            .get("occurredAt")
                            .asString();
            assertThat(OffsetDateTime.parse(occurred).toInstant()).isEqualTo(execution.toInstant());
            var actualLocation =
                    objectMapper
                            .readTree(result.getResponse().getContentAsByteArray())
                            .path("items")
                            .get(0)
                            .path("locationId");
            assertThat(actualLocation.asText(null))
                    .isEqualTo(historical == null ? null : historical.toString());
            assertThat(
                            count(
                                    "select count(*) from asset.equipment_event where equipment_id=? and event_type='USE_STATUS'",
                                    equipment))
                    .isEqualTo(1);
            assertThat(count("select version from asset.equipment where id=?", equipment))
                    .isEqualTo(1);
            assertThat(
                            count(
                                    "select count(*) from sys.aud_log where doc_id=? and action='asset.equipment.business-use-status'",
                                    equipment))
                    .isEqualTo(1);
        }
    }

    @Test
    @DisplayName("AC-ASSET-007 真实在线封存不需手工status权限，设备与申请、来源动作、幂等、履历和审计一起提交")
    void sealsEquipment() throws Exception {
        authorize(true);
        UUID id = change("APPROVED");
        action(id, "execute", "{\"version\":0,\"executedAt\":\"2026-10-21T10:30:00+09:00\"}")
                .andExpect(status().isOk());
        assertThat(deviceStatus(id)).isEqualTo("SEALED");
        assertThat(statusOf(id)).isEqualTo("DONE");
        assertThat(count("select version from asset.equipment where id=?", device(id)))
                .isEqualTo(1);
        assertThat(
                        count(
                                "select count(*) from asset.equipment_change_action where"
                                        + " change_id=?",
                                id))
                .isEqualTo(1);
        assertThat(
                        count(
                                "select count(*) from asset.business_write_receipt where"
                                        + " source_doc_id=? and source_doc_type='EQUIP_CHANGE'",
                                id))
                .isEqualTo(1);
        assertThat(
                        count(
                                "select count(*) from asset.equipment_event where equipment_id=?"
                                        + " and event_type='USE_STATUS'",
                                device(id)))
                .isEqualTo(1);
        assertThat(
                        count(
                                "select count(*) from sys.aud_log where doc_id=? and"
                                        + " action='asset.equipment.business-use-status'",
                                device(id)))
                .isEqualTo(1);
    }

    @Test
    @DisplayName("AC-ASSET-007 启封按申请显式目标状态落库，其他系统字段保持")
    void unsealsEquipment() throws Exception {
        authorize(true);
        UUID id = change("APPROVED");
        authzJdbc.update(
                "update asset.equipment_change set"
                        + " change_type='UNSEAL',status_before='SEALED',status_after='IDLE' where id=?",
                id);
        authzJdbc.update("update asset.equipment set use_status='SEALED' where id=?", device(id));
        action(id, "execute", "{\"version\":0,\"executedAt\":\"2026-10-21T10:30:00+09:00\"}")
                .andExpect(status().isOk());
        assertThat(deviceStatus(id)).isEqualTo("IDLE");
        assertThat(statusOf(id)).isEqualTo("DONE");
    }

    @Test
    @DisplayName("AC-ASSET-007 新动作设备已同目标仅登记幂等，设备完整行不变")
    void recordsNoChange() throws Exception {
        authorize(true);
        UUID id = change("APPROVED");
        authzJdbc.update("update asset.equipment set use_status='SEALED' where id=?", device(id));
        String before =
                authzJdbc.queryForObject(
                        "select to_jsonb(e)::text from asset.equipment e where id=?",
                        String.class,
                        device(id));
        action(id, "execute", "{\"version\":0,\"executedAt\":\"2026-10-21T10:30:00+09:00\"}")
                .andExpect(status().isOk());
        assertThat(
                        authzJdbc.queryForObject(
                                "select to_jsonb(e)::text from asset.equipment e where id=?",
                                String.class,
                                device(id)))
                .isEqualTo(before);
        assertThat(
                        count(
                                "select count(*) from asset.business_write_receipt where"
                                        + " source_doc_id=?",
                                id))
                .isEqualTo(1);
        assertThat(
                        count(
                                "select count(*) from asset.equipment_event where equipment_id=?",
                                device(id)))
                .isZero();
        assertThat(count("select count(*) from sys.aud_log where doc_id=?", device(id))).isZero();
    }

    @Test
    @DisplayName("AC-ASSET-007 状态漂移、封存禁态及启封错误目标全部409，申请与设备不提交")
    void rejectsDriftAndInvalidTargets() throws Exception {
        authorize(true);
        for (String[] data :
                List.of(
                        new String[] {"SEAL", "STANDBY", null, "RUNNING"},
                        new String[] {"SEAL", "PENDING_SCRAP", null, "PENDING_SCRAP"},
                        new String[] {"UNSEAL", "SEALED", "SCRAPPED", "SEALED"},
                        new String[] {"UNSEAL", "STANDBY", "IDLE", "STANDBY"})) {
            UUID id = change("APPROVED");
            authzJdbc.update(
                    "update asset.equipment_change set change_type=?,status_before=?,status_after=?"
                            + " where id=?",
                    data[0],
                    data[1],
                    data[2],
                    id);
            authzJdbc.update(
                    "update asset.equipment set use_status=? where id=?", data[3], device(id));
            action(id, "execute", "{\"version\":0,\"executedAt\":\"2026-10-21T10:30:00+09:00\"}")
                    .andExpect(status().isConflict());
            assertThat(statusOf(id)).isEqualTo("APPROVED");
            assertThat(deviceStatus(id)).isEqualTo(data[3]);
            assertThat(
                            count(
                                    "select count(*) from asset.equipment_change_action where"
                                            + " change_id=?",
                                    id))
                    .isZero();
        }
    }

    @Test
    @DisplayName("AC-ASSET-007 仅申请WRITE不足以改设备，设备范围外404且全部不写")
    void requiresDeviceWrite() throws Exception {
        authorize(false);
        UUID id = change("APPROVED");
        action(id, "execute", "{\"version\":0,\"executedAt\":\"2026-10-21T10:30:00+09:00\"}")
                .andExpect(status().isNotFound());
        assertThat(statusOf(id)).isEqualTo("APPROVED");
        assertThat(deviceStatus(id)).isEqualTo("STANDBY");
    }

    @org.springframework.beans.factory.annotation.Autowired
    com.plant.eam.asset.api.EquipmentBusinessWriteApi writes;

    @org.springframework.beans.factory.annotation.Autowired
    com.plant.eam.asset.app.EquipmentChangeApplyService changes;

    @org.springframework.beans.factory.annotation.Autowired
    org.springframework.transaction.PlatformTransactionManager transactions;

    void directIdentity() {
        var principal =
                new com.plant.eam.common.security.UserPrincipal(
                        users.authorUserId(),
                        personId(users.authorUserId()),
                        users.authorOrgId(),
                        users.authorUsername(),
                        false,
                        List.of());
        SecurityContextHolder.getContext()
                .setAuthentication(
                        new org.springframework.security.authentication
                                .UsernamePasswordAuthenticationToken(
                                principal, null, principal.getAuthorities()));
    }

    @Test
    @DisplayName("AC-ASSET-007 真实动作重放不重复写，异载荷409、伪造动作及无后台身份403")
    void validatesPersistedSourceAndReplays() throws Exception {
        authorize(true);
        UUID id = change("APPROVED");
        action(id, "execute", "{\"version\":0,\"executedAt\":\"2026-10-21T10:30:00+09:00\"}")
                .andExpect(status().isOk());
        UUID actionId =
                authzJdbc.queryForObject(
                        "select id from asset.equipment_change_action where change_id=?",
                        UUID.class,
                        id);
        UUID equipment = device(id);
        var events = replayEvents(equipment);
        // B01 §3.4：状态变化和封存执行是同一来源下的两种不同事实。
        assertThat(events)
                .extracting(ReplayEvent::type, ReplayEvent::docType, ReplayEvent::docId)
                .containsExactlyInAnyOrder(
                        tuple("USE_STATUS", "EQUIP_CHANGE", id), tuple("SEAL", "EQUIP_CHANGE", id));
        assertThat(events).extracting(ReplayEvent::id).doesNotHaveDuplicates();
        var audits = replayAudits(id, equipment);
        assertThat(audits)
                .extracting(ReplayAudit::docId, ReplayAudit::action)
                .containsExactlyInAnyOrder(
                        tuple(id, "asset.change.execute"),
                        tuple(equipment, "asset.equipment.business-use-status"));
        var receipts = replayReceipts(id);
        assertThat(receipts)
                .singleElement()
                .satisfies(
                        row ->
                                assertThat(row)
                                        .containsEntry("source_doc_type", "EQUIP_CHANGE")
                                        .containsEntry("action_instance_id", actionId)
                                        .containsEntry("equipment_id", equipment)
                                        .containsEntry("write_kind", "USE_STATUS"));
        assertThat(deviceStatus(id)).isEqualTo("SEALED");
        assertThat(count("select version from asset.equipment where id=?", equipment)).isOne();
        assertThat(statusOf(id)).isEqualTo("DONE");
        assertThat(versionOf(id)).isOne();
        assertThat(transitionsOf(id)).containsExactly("APPROVED>DONE");
        var executedAt = executedAtOf(id);
        var payload =
                objectMapper.readTree(
                        authzJdbc.queryForObject(
                                "select payload::text from asset.equipment_change_action where"
                                        + " id=?",
                                String.class,
                                actionId));
        var request =
                new com.plant.eam.asset.spi.EquipmentBusinessSourceProvider.Request(
                        "EQUIP_CHANGE",
                        id,
                        actionId,
                        device(id),
                        com.plant.eam.asset.spi.EquipmentBusinessSourceProvider.WriteKind
                                .USE_STATUS,
                        payload);
        directIdentity();
        assertThat(writes.setUseStatus(request).replayed()).isTrue();
        var changed = payload.deepCopy();
        ((tools.jackson.databind.node.ObjectNode) changed).put("status", "RUNNING");
        assertThatThrownBy(
                        () ->
                                writes.setUseStatus(
                                        new com.plant.eam.asset.spi.EquipmentBusinessSourceProvider
                                                .Request(
                                                "EQUIP_CHANGE",
                                                id,
                                                actionId,
                                                device(id),
                                                request.kind(),
                                                changed)))
                .isInstanceOf(com.plant.eam.common.api.BizException.class)
                .satisfies(
                        e ->
                                assertThat(((com.plant.eam.common.api.BizException) e).code())
                                        .isEqualTo("COMMON-409-VERSION"));
        assertThatThrownBy(
                        () ->
                                writes.setUseStatus(
                                        new com.plant.eam.asset.spi.EquipmentBusinessSourceProvider
                                                .Request(
                                                "EQUIP_CHANGE",
                                                id,
                                                UUID.randomUUID(),
                                                device(id),
                                                request.kind(),
                                                payload)))
                .isInstanceOf(com.plant.eam.common.api.BizException.class)
                .satisfies(
                        e ->
                                assertThat(((com.plant.eam.common.api.BizException) e).code())
                                        .isEqualTo("COMMON-403"));
        SecurityContextHolder.clearContext();
        assertThatThrownBy(() -> writes.setUseStatus(request))
                .isInstanceOf(com.plant.eam.common.api.BizException.class)
                .satisfies(
                        e ->
                                assertThat(((com.plant.eam.common.api.BizException) e).code())
                                        .isEqualTo("COMMON-403"));
        assertThat(
                        authzJdbc.queryForList(
                                "select id from asset.equipment_change_action where change_id=?",
                                UUID.class,
                                id))
                .containsExactly(actionId);
        assertThat(replayEvents(equipment)).containsExactlyInAnyOrderElementsOf(events);
        assertThat(replayAudits(id, equipment)).containsExactlyInAnyOrderElementsOf(audits);
        assertThat(replayReceipts(id)).containsExactlyElementsOf(receipts);
        assertThat(deviceStatus(id)).isEqualTo("SEALED");
        assertThat(count("select version from asset.equipment where id=?", equipment)).isOne();
        assertThat(statusOf(id)).isEqualTo("DONE");
        assertThat(versionOf(id)).isOne();
        assertThat(executedAtOf(id)).isEqualTo(executedAt);
        assertThat(transitionsOf(id)).containsExactly("APPROVED>DONE");
    }

    private record ReplayEvent(
            UUID id, String type, String docType, UUID docId, OffsetDateTime occurredAt) {}

    private List<ReplayEvent> replayEvents(UUID equipment) {
        // 仅按设备取证，不按事件类型或来源筛掉意外多写。
        return authzJdbc.query(
                "select id,event_type,source_doc_type,source_doc_id,occurred_at"
                        + " from asset.equipment_event where equipment_id=?",
                (rs, n) ->
                        new ReplayEvent(
                                rs.getObject("id", UUID.class),
                                rs.getString("event_type"),
                                rs.getString("source_doc_type"),
                                rs.getObject("source_doc_id", UUID.class),
                                rs.getObject("occurred_at", OffsetDateTime.class)),
                equipment);
    }

    private record ReplayAudit(UUID id, OffsetDateTime loggedAt, UUID docId, String action) {}

    private List<ReplayAudit> replayAudits(UUID id, UUID equipment) {
        return authzJdbc.query(
                "select id,logged_at,doc_id,action from sys.aud_log where doc_id in (?,?)",
                (rs, n) ->
                        new ReplayAudit(
                                rs.getObject("id", UUID.class),
                                rs.getObject("logged_at", OffsetDateTime.class),
                                rs.getObject("doc_id", UUID.class),
                                rs.getString("action")),
                id,
                equipment);
    }

    private List<Map<String, Object>> replayReceipts(UUID id) {
        return authzJdbc.queryForList(
                "select id,source_doc_type,action_instance_id,equipment_id,write_kind,payload::text,result::text"
                        + " from asset.business_write_receipt where source_doc_id=?",
                id);
    }

    @Test
    @DisplayName("AC-ASSET-007 提交前动作证明晚变全部回滚，运行账号不能更新或删除证明")
    void rollsBackProofTampering() throws Exception {
        authorize(true);
        UUID id = change("APPROVED");
        directIdentity();
        var request = new com.plant.eam.asset.api.EquipmentChangeActionRequest();
        request.setVersion(objectMapper.readTree("0"));
        request.setExecutedAt(OffsetDateTime.parse("2026-10-21T10:30:00+09:00"));
        var returned = new java.util.concurrent.atomic.AtomicBoolean();
        assertThatThrownBy(
                        () ->
                                new org.springframework.transaction.support.TransactionTemplate(
                                                transactions)
                                        .executeWithoutResult(
                                                tx -> {
                                                    assertThat(
                                                                    changes.execute(id, request)
                                                                            .status())
                                                            .isEqualTo("DONE");
                                                    returned.set(true);
                                                    authzJdbc.update(
                                                            "update asset.equipment_change_action"
                                                                    + " set version=99 where"
                                                                    + " change_id=?",
                                                            id);
                                                }))
                .isInstanceOf(com.plant.eam.common.api.BizException.class);
        assertThat(returned).isTrue();
        assertThat(statusOf(id)).isEqualTo("APPROVED");
        assertThat(deviceStatus(id)).isEqualTo("STANDBY");
        assertThat(count("select count(*) from sys.aud_log where doc_id=?", id)).isZero();
        assertThat(
                        count(
                                "select count(*) from sys.lc_state_log where"
                                        + " doc_type='EQUIP_CHANGE' and doc_id=?",
                                id))
                .isZero();
        assertThat(
                        count(
                                "select count(*) from asset.equipment_change_action where"
                                        + " change_id=?",
                                id))
                .isZero();
        assertThat(
                        count(
                                "select count(*) from asset.business_write_receipt where"
                                        + " source_doc_id=?",
                                id))
                .isZero();
        assertThat(
                        count(
                                "select count(*) from asset.equipment_event where equipment_id=?",
                                device(id)))
                .isZero();
        assertThat(count("select count(*) from sys.aud_log where doc_id=?", device(id))).isZero();
        assertThat(
                        authzJdbc.queryForObject(
                                "select"
                                        + " has_table_privilege('eam_app','asset.equipment_change_action','UPDATE')"
                                        + " or has_table_privilege('eam_app','asset.equipment_change_action','DELETE')",
                                Boolean.class))
                .isFalse();
    }

    @Test
    @DisplayName("AC-ASSET-007 缺设备WRITE不预告execute动作")
    void hidesExecuteWithoutEquipmentWrite() throws Exception {
        authorize(false);
        UUID id = change("APPROVED");
        mockMvc.perform(get("/api/v1/asset/changes/{id}", id).session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.availableActions").isEmpty());
    }

    @Test
    @DisplayName("AC-ASSET-007 申请长原因完整保留，状态摘要容量不阻断有效审批执行")
    void preservesLongApprovedReason() throws Exception {
        authorize(true);
        UUID id = change("APPROVED");
        String reason = "完整审批原因".repeat(80);
        authzJdbc.update("update asset.equipment_change set reason=? where id=?", reason, id);
        action(id, "execute", "{\"version\":0,\"executedAt\":\"2026-10-21T10:30:00+09:00\"}")
                .andExpect(status().isOk());
        assertThat(deviceStatus(id)).isEqualTo("SEALED");
        assertThat(
                        authzJdbc.queryForObject(
                                "select reason from asset.equipment_change where id=?",
                                String.class,
                                id))
                .isEqualTo(reason);
        assertThat(
                        authzJdbc.queryForObject(
                                "select source_snapshot->>'reason' from"
                                        + " asset.equipment_change_action where change_id=?",
                                String.class,
                                id))
                .isEqualTo(reason);
    }

    @ParameterizedTest
    @ValueSource(strings = {"SEAL", "UNSEAL"})
    @DisplayName("AC-ASSET-007 封存或启封只记录实际发生的执行时间，未来时间不留下部分写入")
    void sealOrUnsealRejectsFutureActualTimeAndAllowsRealTime(String type) throws Exception {
        authorize(true);
        UUID id = change("APPROVED");
        UUID deviceId = device(id);
        String original = "SEAL".equals(type) ? "STANDBY" : "SEALED";
        String target = "SEAL".equals(type) ? "SEALED" : "STANDBY";
        if ("UNSEAL".equals(type)) {
            authzJdbc.update(
                    "update asset.equipment_change set change_type=?,status_before=?,status_after=? where id=?",
                    type,
                    original,
                    target,
                    id);
            authzJdbc.update(
                    "update asset.equipment set use_status=? where id=?", original, deviceId);
        }

        var future = OffsetDateTime.now(clock).plusDays(1).withOffsetSameInstant(ZoneOffset.UTC);
        action(
                        id,
                        "execute",
                        objectMapper.writeValueAsString(
                                Map.of("version", 0, "executedAt", future.toString())))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ASSET-029"));

        assertThat(statusOf(id)).isEqualTo("APPROVED");
        assertThat(versionOf(id)).isZero();
        assertThat(executedAtOf(id)).isNull();
        assertThat(deviceStatus(id)).isEqualTo(original);
        assertThat(transitionsOf(id)).isEmpty();
        assertThat(count("select version from asset.equipment where id=?", deviceId)).isZero();
        assertThat(
                        count(
                                "select count(*) from asset.equipment_change_action where change_id=?",
                                id))
                .isZero();
        assertThat(
                        count(
                                "select count(*) from asset.business_write_receipt where source_doc_id=?",
                                id))
                .isZero();
        assertThat(
                        count(
                                "select count(*) from asset.equipment_event where equipment_id=?",
                                deviceId))
                .isZero();
        assertThat(
                        count(
                                "select count(*) from sys.aud_log where doc_id=? and action='asset.change.execute'",
                                id))
                .isZero();

        var actual =
                OffsetDateTime.now(clock)
                        .truncatedTo(ChronoUnit.MICROS)
                        .withOffsetSameInstant(ZoneOffset.ofHours(-4));
        action(
                        id,
                        "execute",
                        objectMapper.writeValueAsString(
                                Map.of("version", 0, "executedAt", actual.toString())))
                .andExpect(status().isOk());
        assertThat(statusOf(id)).isEqualTo("DONE");
        assertThat(deviceStatus(id)).isEqualTo(target);
        assertThat(executedAtOf(id).toInstant()).isEqualTo(actual.toInstant());
        assertThat(transitionsOf(id)).containsExactly("APPROVED>DONE");
        assertThat(
                        count(
                                "select count(*) from asset.equipment_change_action where change_id=?",
                                id))
                .isOne();
        assertThat(
                        count(
                                "select count(*) from asset.business_write_receipt where source_doc_id=?",
                                id))
                .isOne();
    }
}
