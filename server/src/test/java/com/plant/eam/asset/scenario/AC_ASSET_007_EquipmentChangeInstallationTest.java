package com.plant.eam.asset.scenario;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.plant.eam.authz.support.AuthzScenarioSupport;
import com.plant.eam.support.DemoIntegrationTest;
import com.plant.eam.support.DemoScenarioSupport.DemoUsers;
import java.time.OffsetDateTime;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.core.context.SecurityContextHolder;

@DemoIntegrationTest
@DisplayName("AC-ASSET-007 Q582真实拆装及调拨")
class AC_ASSET_007_EquipmentChangeInstallationTest extends AuthzScenarioSupport {
    static final AtomicInteger codes = new AtomicInteger(7600000);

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

    static final String AT = "2020-01-02T00:00:00Z";

    void authorizeInstallation(boolean write) throws Exception {
        authorize(write);
        grant("asset:location:view");
        authzJdbc.update(
                "insert into sys.auth_scope_rule(id,role_id,access,doc_types,org_scope,version)"
                        + " values(?,?,'READ',ARRAY['ASSET_LOCATION']::varchar(40)[],'ALL',0)",
                UUID.randomUUID(),
                role);
    }

    UUID location() {
        UUID id = UUID.randomUUID();
        authzJdbc.update(
                "insert into"
                        + " asset.location(id,path,depth,node_type,code,tag_no,name,effective_owner_org_id)"
                        + " values(?,?,1,'TAG',?,?,'拆装测试位号',?)",
                id,
                "/" + id + "/",
                id.toString().substring(0, 18),
                "P-" + codes.incrementAndGet(),
                users.authorOrgId());
        return id;
    }

    UUID installationChange(String type, UUID from, UUID target) {
        UUID id = change("APPROVED");
        authzJdbc.update(
                "update asset.equipment_change set"
                        + " change_type=?,from_location_id=?,to_location_id=? where id=?",
                type,
                from,
                target,
                id);
        if (from != null) {
            authzJdbc.update(
                    "update asset.equipment e set"
                            + " location_id=l.id,tag_no=l.tag_no,unit_id=l.unit_id from asset.location"
                            + " l where e.id=? and l.id=?",
                    device(id),
                    from);
            authzJdbc.update(
                    "insert into asset.install_hist(equipment_id,location_id,installed_at)"
                            + " values(?,?,'2020-01-01T00:00:00Z')",
                    device(id),
                    from);
        }
        return id;
    }

    void execute(UUID id) throws Exception {
        action(id, "execute", "{\"version\":0,\"executedAt\":\"" + AT + "\"}")
                .andExpect(status().isOk());
    }

    @Test
    @DisplayName("AC-ASSET-007 安装写真实安装历史、位置快照、父版本及来源并保持其他状态")
    void installs() throws Exception {
        authorizeInstallation(true);
        UUID target = location(), id = installationChange("INSTALL", null, target);
        execute(id);
        String tag =
                authzJdbc.queryForObject(
                        "select tag_no from asset.location where id=?", String.class, target);
        assertThat(
                        authzJdbc.queryForObject(
                                "select title from sys.srch_doc where doc_type='EQUIPMENT' and doc_id=? and enabled",
                                String.class,
                                device(id)))
                .isEqualTo(tag + " 变动申请设备");
        assertThat(
                        authzJdbc.queryForObject(
                                "select location_id from asset.equipment where id=?",
                                UUID.class,
                                device(id)))
                .isEqualTo(target);
        assertThat(count("select version from asset.equipment where id=?", device(id)))
                .isEqualTo(1);
        assertThat(deviceStatus(id)).isEqualTo("STANDBY");
        assertThat(
                        count(
                                "select count(*) from asset.install_hist where equipment_id=? and"
                                        + " removed_at is null and"
                                        + " install_source->>'docType'='EQUIP_CHANGE'",
                                device(id)))
                .isEqualTo(1);
        assertThat(
                        count(
                                "select count(*) from asset.equipment_event where equipment_id=?"
                                        + " and event_type='INSTALL'",
                                device(id)))
                .isEqualTo(1);
        assertThat(
                        count(
                                "select count(*) from asset.business_write_receipt where"
                                        + " source_doc_id=? and write_kind='INSTALLATION'",
                                id))
                .isEqualTo(1);
        assertThat(
                        count(
                                "select count(*) from sys.aud_log where doc_id=? and"
                                        + " action='asset.equipment.business-installation'",
                                device(id)))
                .isEqualTo(1);
    }

    @Test
    @DisplayName("AC-ASSET-007 拆下清位置位号装置并关闭真实历史保留最后属地")
    void removes() throws Exception {
        authorizeInstallation(true);
        UUID id = installationChange("REMOVE", location(), null);
        execute(id);
        assertThat(
                        authzJdbc.queryForObject(
                                "select title from sys.srch_doc where doc_type='EQUIPMENT' and doc_id=? and enabled",
                                String.class,
                                device(id)))
                .isEqualTo("变动申请设备");
        var row =
                authzJdbc.queryForMap(
                        "select location_id,tag_no,unit_id,owner_org_id from asset.equipment where"
                                + " id=?",
                        device(id));
        assertThat(row.get("location_id")).isNull();
        assertThat(row.get("tag_no")).isNull();
        assertThat(row.get("unit_id")).isNull();
        assertThat(row.get("owner_org_id")).isEqualTo(users.authorOrgId());
        assertThat(
                        count(
                                "select count(*) from asset.install_hist where equipment_id=? and"
                                        + " removed_at='2020-01-02T00:00:00Z' and"
                                        + " remove_source->>'docType'='EQUIP_CHANGE'",
                                device(id)))
                .isEqualTo(1);
        assertThat(
                        count(
                                "select count(*) from asset.equipment_event where equipment_id=?"
                                        + " and event_type='REMOVE'",
                                device(id)))
                .isEqualTo(1);
    }

    @Test
    @DisplayName("AC-ASSET-007 调拨在写入新安装失败时一并回滚原安装、来源和事件")
    void installationFailurePreservesOldInstallation() throws Exception {
        authorizeInstallation(true);
        UUID source = location(),
                target = location(),
                id = installationChange("TRANSFER", source, target);
        UUID equipment = device(id);
        var original =
                authzJdbc.queryForList(
                        "select * from asset.install_hist where equipment_id=?", equipment);
        authzJdbc.execute(
                "alter table asset.install_hist add constraint fail_new_installation check (install_source is null) not valid");
        try {
            action(id, "execute", "{\"version\":0,\"executedAt\":\"" + AT + "\"}")
                    .andExpect(status().is5xxServerError());
        } finally {
            authzJdbc.execute(
                    "alter table asset.install_hist drop constraint fail_new_installation");
        }
        assertThat(statusOf(id)).isEqualTo("APPROVED");
        assertThat(
                        authzJdbc.queryForList(
                                "select * from asset.install_hist where equipment_id=?", equipment))
                .isEqualTo(original);
        assertThat(
                        count(
                                "select count(*) from asset.equipment_event where equipment_id=?",
                                equipment))
                .isZero();
        assertThat(
                        authzJdbc.queryForObject(
                                "select location_id from asset.equipment where id=?",
                                UUID.class,
                                equipment))
                .isEqualTo(source);
        execute(id);
        assertThat(
                        authzJdbc.queryForObject(
                                "select location_id from asset.equipment where id=?",
                                UUID.class,
                                equipment))
                .isEqualTo(target);
    }

    @Test
    @DisplayName("AC-ASSET-007 调拨以同一业务时刻关闭旧安装并开始新安装")
    void transfers() throws Exception {
        authorizeInstallation(true);
        UUID target = location(), id = installationChange("TRANSFER", location(), target);
        execute(id);
        assertThat(
                        authzJdbc.queryForObject(
                                "select location_id from asset.equipment where id=?",
                                UUID.class,
                                device(id)))
                .isEqualTo(target);
        assertThat(
                        count(
                                "select count(*) from asset.install_hist where equipment_id=?",
                                device(id)))
                .isEqualTo(2);
        assertThat(
                        count(
                                "select count(*) from asset.install_hist a join asset.install_hist"
                                        + " b on a.equipment_id=b.equipment_id and a.id<>b.id and"
                                        + " a.removed_at=b.installed_at where a.equipment_id=?",
                                device(id)))
                .isEqualTo(1);
        assertThat(
                        count(
                                "select count(*) from asset.equipment_event where equipment_id=?"
                                        + " and event_type in ('INSTALL','REMOVE','TRANSFER')",
                                device(id)))
                .isEqualTo(3);
    }

    @Test
    @DisplayName("AC-ASSET-007 未来时间、早于原安装及占用目标409，来源动作与实际变化均回滚")
    void rejectsTimeAndOccupation() throws Exception {
        authorizeInstallation(true);
        for (String scenario : List.of("future", "past", "occupied", "history")) {
            UUID target = location(), id = installationChange("TRANSFER", location(), target);
            String at =
                    scenario.equals("future")
                            ? "2099-01-01T00:00:00Z"
                            : scenario.equals("past") ? "2019-12-31T00:00:00Z" : AT;
            if (scenario.equals("occupied"))
                authzJdbc.update(
                        "update asset.equipment set location_id=? where id=?",
                        target,
                        equipment(users.authorOrgId()));
            if (scenario.equals("history"))
                authzJdbc.update(
                        "insert into"
                                + " asset.install_hist(equipment_id,location_id,installed_at,removed_at)"
                                + " values(?,?,'2020-01-03T00:00:00Z','2020-01-04T00:00:00Z')",
                        equipment(users.authorOrgId()),
                        target);
            String before =
                    authzJdbc.queryForObject(
                            "select to_jsonb(e)::text from asset.equipment e where id=?",
                            String.class,
                            device(id));
            action(id, "execute", "{\"version\":0,\"executedAt\":\"" + at + "\"}")
                    .andExpect(status().isConflict());
            assertThat(statusOf(id)).isEqualTo("APPROVED");
            assertThat(
                            authzJdbc.queryForObject(
                                    "select to_jsonb(e)::text from asset.equipment e where id=?",
                                    String.class,
                                    device(id)))
                    .isEqualTo(before);
            assertThat(
                            count(
                                    "select count(*) from asset.equipment_change_action where"
                                            + " change_id=?",
                                    id))
                    .isZero();
        }
    }

    @Test
    @DisplayName("AC-ASSET-007 资格与位置属地状态快照漂移409，禁止报废态拆装")
    void rejectsEligibilityAndDrift() throws Exception {
        authorizeInstallation(true);
        for (String scenario :
                List.of(
                        "install-installed",
                        "remove-uninstalled",
                        "remove-target",
                        "custodian-installed",
                        "missing-target",
                        "location-drift",
                        "owner-drift",
                        "status-drift",
                        "scrapped",
                        "disabled")) {
            UUID target = location();
            String type =
                    scenario.startsWith("remove")
                            ? "REMOVE"
                            : scenario.equals("custodian-installed") ? "TRANSFER" : "INSTALL";
            UUID from =
                    Set.of("install-installed", "remove-target", "custodian-installed")
                                    .contains(scenario)
                            ? location()
                            : null;
            UUID id =
                    installationChange(
                            type,
                            from,
                            Set.of("remove-uninstalled", "custodian-installed", "missing-target")
                                            .contains(scenario)
                                    ? null
                                    : target);
            if (scenario.equals("custodian-installed"))
                authzJdbc.update(
                        "update asset.equipment_change set to_owner_org_id=? where id=?",
                        users.authorOrgId(),
                        id);
            if (scenario.equals("location-drift"))
                authzJdbc.update(
                        "update asset.equipment_change set from_location_id=? where id=?",
                        location(),
                        id);
            if (scenario.equals("owner-drift"))
                authzJdbc.update(
                        "update asset.equipment_change set from_owner_org_id=null where id=?", id);
            if (scenario.equals("status-drift"))
                authzJdbc.update(
                        "update asset.equipment set use_status='RUNNING' where id=?", device(id));
            if (scenario.equals("scrapped")) {
                authzJdbc.update(
                        "update asset.equipment set use_status='SCRAPPED' where id=?", device(id));
                authzJdbc.update(
                        "update asset.equipment_change set status_before='SCRAPPED' where id=?",
                        id);
            }
            if (scenario.equals("disabled"))
                authzJdbc.update("update asset.location set status='DISABLED' where id=?", target);
            action(id, "execute", "{\"version\":0,\"executedAt\":\"" + AT + "\"}")
                    .andExpect(status().isConflict());
            assertThat(statusOf(id)).isEqualTo("APPROVED");
            assertThat(
                            count(
                                    "select count(*) from asset.equipment_change_action where"
                                            + " change_id=?",
                                    id))
                    .isZero();
        }
    }

    @Test
    @DisplayName("AC-ASSET-007 无设备WRITE或无目标READ拒绝安装且不预告设备越权execute")
    void requiresEquipmentWriteAndTargetRead() throws Exception {
        authorizeInstallation(false);
        UUID id = installationChange("INSTALL", null, location());
        mockMvc.perform(get("/api/v1/asset/changes/{id}", id).session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.availableActions").isEmpty());
        action(id, "execute", "{\"version\":0,\"executedAt\":\"" + AT + "\"}")
                .andExpect(status().isNotFound());
        scopeRule("WRITE", "EQUIPMENT", "D-A");
        authzJdbc.update(
                "delete from sys.auth_scope_rule where role_id=? and"
                        + " 'ASSET_LOCATION'=any(doc_types)",
                role);
        refreshAuthorization();
        action(id, "execute", "{\"version\":0,\"executedAt\":\"" + AT + "\"}")
                .andExpect(status().isNotFound());
        assertThat(statusOf(id)).isEqualTo("APPROVED");
        assertThat(
                        count(
                                "select count(*) from asset.equipment_change_action where"
                                        + " change_id=?",
                                id))
                .isZero();
    }

    UUID otherOrg() {
        return authzJdbc.queryForObject(
                "select org_unit_id from sys.org_person where id=?",
                UUID.class,
                personId(users.approverUserId()));
    }

    void refreshAuthorization() {
        authzJdbc.update("update sys.auth_version set version=version+1 where id=1");
    }

    void authorizeCustodian() {
        grant("sys:org:view");
        authzJdbc.update(
                "insert into sys.auth_scope_rule(id,role_id,access,doc_types,org_scope,version)"
                        + " values(?,?,'READ',ARRAY['ORG_UNIT']::varchar(40)[],'ALL',0)",
                UUID.randomUUID(),
                role);
    }

    @Test
    @DisplayName("AC-ASSET-007 未安装显式换保管单位与拆下指定保管单位真实生效且状态保持")
    void changesExplicitCustodian() throws Exception {
        authorizeInstallation(true);
        authorizeCustodian();
        UUID owner = otherOrg();
        for (String type : List.of("TRANSFER", "REMOVE")) {
            UUID id = installationChange(type, type.equals("REMOVE") ? location() : null, null);
            authzJdbc.update(
                    "update asset.equipment_change set to_owner_org_id=? where id=?", owner, id);
            execute(id);
            assertThat(
                            authzJdbc.queryForObject(
                                    "select owner_org_id from asset.equipment where id=?",
                                    UUID.class,
                                    device(id)))
                    .isEqualTo(owner);
            assertThat(
                            authzJdbc.queryForObject(
                                    "select location_id from asset.equipment where id=?",
                                    UUID.class,
                                    device(id)))
                    .isNull();
            assertThat(deviceStatus(id)).isEqualTo("STANDBY");
            assertThat(
                            count(
                                    "select count(*) from asset.install_hist where equipment_id=?"
                                            + " and removed_at is null",
                                    device(id)))
                    .isZero();
        }
    }

    @Test
    @DisplayName("AC-ASSET-007 拟属地WRITE不足404，真实位置派生属地装置位号而非申请自报")
    void requiresProposedWriteAndDerivesSnapshots() throws Exception {
        authorizeInstallation(true);
        UUID owner = otherOrg(), target = location(), unit = location();
        authzJdbc.update("update asset.location set node_type='UNIT',tag_no=null where id=?", unit);
        authzJdbc.update(
                "update asset.location set effective_owner_org_id=?,unit_id=? where id=?",
                owner,
                unit,
                target);
        UUID id = installationChange("INSTALL", null, target);
        authzJdbc.update(
                "update asset.equipment_change set to_owner_org_id=? where id=?",
                users.authorOrgId(),
                id);
        authzJdbc.update(
                "update sys.auth_scope_rule set org_scope='SELF_ORG' where role_id=? and"
                        + " 'EQUIPMENT'=any(doc_types)",
                role);
        action(id, "execute", "{\"version\":0,\"executedAt\":\"" + AT + "\"}")
                .andExpect(status().isNotFound());
        assertThat(statusOf(id)).isEqualTo("APPROVED");
        assertThat(
                        count(
                                "select count(*) from asset.equipment_change_action where"
                                        + " change_id=?",
                                id))
                .isZero();
        authzJdbc.update(
                "update sys.auth_scope_rule set org_scope='ALL' where role_id=? and"
                        + " 'EQUIPMENT'=any(doc_types)",
                role);
        refreshAuthorization();
        execute(id);
        var row =
                authzJdbc.queryForMap(
                        "select owner_org_id,unit_id,tag_no from asset.equipment where id=?",
                        device(id));
        assertThat(row.get("owner_org_id")).isEqualTo(owner);
        assertThat(row.get("unit_id")).isEqualTo(unit);
        assertThat(row.get("tag_no"))
                .isEqualTo(
                        authzJdbc.queryForObject(
                                "select tag_no from asset.location where id=?",
                                String.class,
                                target));
    }

    @org.springframework.beans.factory.annotation.Autowired
    com.plant.eam.asset.api.EquipmentInstallationWriteApi installations;

    @Test
    @DisplayName("AC-ASSET-007 纳秒执行时间先按完整值校验，再统一微秒存储于申请动作安装历史")
    void normalizesExecutionPrecision() throws Exception {
        authorizeInstallation(true);
        UUID id = installationChange("INSTALL", null, location());
        action(id, "execute", "{\"version\":0,\"executedAt\":\"2020-01-02T00:00:00.123456789Z\"}")
                .andExpect(status().isOk());
        assertThat(executedAtOf(id).toInstant())
                .isEqualTo(java.time.Instant.parse("2020-01-02T00:00:00.123456Z"));
        assertThat(
                        authzJdbc
                                .queryForObject(
                                        "select installed_at from asset.install_hist where"
                                                + " equipment_id=?",
                                        OffsetDateTime.class,
                                        device(id))
                                .toInstant())
                .isEqualTo(executedAtOf(id).toInstant());
        assertThat(
                        authzJdbc
                                .queryForObject(
                                        "select executed_at from asset.equipment_change_action"
                                                + " where change_id=?",
                                        OffsetDateTime.class,
                                        id)
                                .toInstant())
                .isEqualTo(executedAtOf(id).toInstant());
    }

    @Test
    @DisplayName("AC-ASSET-007 原拟WRITE按当前真实设备维度，不能额外要求申请历史专业域的设备权限")
    void usesActualEquipmentScopeDimensions() throws Exception {
        authorizeInstallation(true);
        UUID id = installationChange("INSTALL", null, location());
        authzJdbc.update(
                "update asset.equip_class set domain_code='D-B' where id=(select class_id from"
                        + " asset.equipment where id=?)",
                device(id));
        authzJdbc.update("update asset.equipment set domain_code='D-B' where id=?", device(id));
        authzJdbc.update(
                "delete from sys.auth_scope_rule where role_id=? and 'EQUIPMENT'=any(doc_types)",
                role);
        scopeRule("WRITE", "EQUIPMENT", "D-B");
        refreshAuthorization();
        execute(id);
        assertThat(statusOf(id)).isEqualTo("DONE");
        assertThat(count("select version from asset.equipment where id=?", device(id)))
                .isEqualTo(1);
    }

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
    @DisplayName("AC-ASSET-007 拆装真实动作来源回放不重写，异载荷/假动作/后台无证明拒绝")
    void replaysRealSourceOnly() throws Exception {
        authorizeInstallation(true);
        UUID id = installationChange("INSTALL", null, location());
        execute(id);
        directIdentity();
        UUID actionId =
                authzJdbc.queryForObject(
                        "select id from asset.equipment_change_action where change_id=?",
                        UUID.class,
                        id);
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
                                .INSTALLATION,
                        payload);
        assertThat(installations.execute(request).replayed()).isTrue();
        var different = payload.deepCopy();
        ((tools.jackson.databind.node.ObjectNode) different)
                .put("executedAt", "2020-01-03T00:00:00Z");
        assertThatThrownBy(
                        () ->
                                installations.execute(
                                        new com.plant.eam.asset.spi.EquipmentBusinessSourceProvider
                                                .Request(
                                                "EQUIP_CHANGE",
                                                id,
                                                actionId,
                                                device(id),
                                                request.kind(),
                                                different)))
                .isInstanceOf(com.plant.eam.common.api.BizException.class)
                .satisfies(
                        e ->
                                assertThat(((com.plant.eam.common.api.BizException) e).code())
                                        .isEqualTo("COMMON-409-VERSION"));
        assertThatThrownBy(
                        () ->
                                installations.execute(
                                        new com.plant.eam.asset.spi.EquipmentBusinessSourceProvider
                                                .Request(
                                                "EQUIP_CHANGE",
                                                id,
                                                UUID.randomUUID(),
                                                device(id),
                                                request.kind(),
                                                payload)))
                .isInstanceOf(com.plant.eam.common.api.BizException.class);
        SecurityContextHolder.clearContext();
        assertThatThrownBy(() -> installations.execute(request))
                .isInstanceOf(com.plant.eam.common.api.BizException.class);
        assertThat(
                        count(
                                "select count(*) from asset.install_hist where equipment_id=?",
                                device(id)))
                .isEqualTo(1);
        assertThat(count("select version from asset.equipment where id=?", device(id)))
                .isEqualTo(1);
    }

    @Test
    @DisplayName("AC-ASSET-007 已实际完成拆装并返回DONE后历史/位置/来源晚变或身份丢失提交拒绝且完整回滚")
    void rollsBackAfterRealWrites() throws Exception {
        authorizeInstallation(true);
        for (String scenario : List.of("history", "position", "proof", "identity")) {
            UUID target = location(), id = installationChange("TRANSFER", location(), target);
            String before =
                    authzJdbc.queryForObject(
                            "select to_jsonb(e)::text from asset.equipment e where id=?",
                            String.class,
                            device(id));
            directIdentity();
            var command = new com.plant.eam.asset.api.EquipmentChangeActionRequest();
            command.setVersion(objectMapper.readTree("0"));
            command.setExecutedAt(OffsetDateTime.parse(AT));
            var reached = new java.util.concurrent.atomic.AtomicBoolean();
            assertThatThrownBy(
                            () ->
                                    new org.springframework.transaction.support.TransactionTemplate(
                                                    transactions)
                                            .executeWithoutResult(
                                                    tx -> {
                                                        assertThat(
                                                                        changes.execute(id, command)
                                                                                .status())
                                                                .isEqualTo("DONE");
                                                        assertThat(
                                                                        count(
                                                                                "select count(*)"
                                                                                        + " from"
                                                                                        + " asset.install_hist"
                                                                                        + " where"
                                                                                        + " equipment_id=?",
                                                                                device(id)))
                                                                .isEqualTo(2);
                                                        assertThat(
                                                                        authzJdbc.queryForObject(
                                                                                "select location_id"
                                                                                        + " from"
                                                                                        + " asset.equipment"
                                                                                        + " where id=?",
                                                                                UUID.class,
                                                                                device(id)))
                                                                .isEqualTo(target);
                                                        reached.set(true);
                                                        switch (scenario) {
                                                            case "history" ->
                                                                    authzJdbc.update(
                                                                            "update"
                                                                                    + " asset.install_hist"
                                                                                    + " set created_at=created_at+interval"
                                                                                    + " '1 second'"
                                                                                    + " where"
                                                                                    + " equipment_id=?",
                                                                            device(id));
                                                            case "position" ->
                                                                    authzJdbc.update(
                                                                            "update asset.location"
                                                                                    + " set status='DISABLED'"
                                                                                    + " where id=?",
                                                                            target);
                                                            case "proof" ->
                                                                    authzJdbc.update(
                                                                            "update"
                                                                                    + " asset.equipment_change_action"
                                                                                    + " set version=99"
                                                                                    + " where"
                                                                                    + " change_id=?",
                                                                            id);
                                                            default ->
                                                                    SecurityContextHolder
                                                                            .clearContext();
                                                        }
                                                    }))
                    .isInstanceOf(com.plant.eam.common.api.BizException.class);
            assertThat(reached).isTrue();
            assertThat(statusOf(id)).isEqualTo("APPROVED");
            assertThat(
                            authzJdbc.queryForObject(
                                    "select to_jsonb(e)::text from asset.equipment e where id=?",
                                    String.class,
                                    device(id)))
                    .isEqualTo(before);
            assertThat(
                            count(
                                    "select count(*) from asset.install_hist where equipment_id=?"
                                            + " and removed_at is null",
                                    device(id)))
                    .isEqualTo(1);
            assertThat(
                            count(
                                    "select count(*) from asset.equipment_event where"
                                            + " equipment_id=?",
                                    device(id)))
                    .isZero();
            assertThat(
                            count(
                                    "select count(*) from asset.business_write_receipt where"
                                            + " source_doc_id=?",
                                    id))
                    .isZero();
            assertThat(
                            count(
                                    "select count(*) from asset.equipment_change_action where"
                                            + " change_id=?",
                                    id))
                    .isZero();
            assertThat(count("select count(*) from sys.aud_log where doc_id=?", id)).isZero();
            assertThat(count("select count(*) from sys.aud_log where doc_id=?", device(id)))
                    .isZero();
            assertThat(
                            count(
                                    "select count(*) from sys.lc_state_log where doc_id=? and"
                                            + " doc_type='EQUIP_CHANGE'",
                                    id))
                    .isZero();
        }
    }

    private static final String REPL = "/api/v1/asset/replacements";

    record Pair(UUID out, UUID in, UUID old, UUID spare, UUID tag) {}

    Pair pair() throws Exception {
        authorizeInstallation(true);
        grantUserPermission(users.authorUserId(), "asset:change:apply");
        grantUserPermission(users.authorUserId(), "asset:equipment:view");
        grantUserPermission(users.approverUserId(), "sys:flow:admin");
        session = login(users.authorUsername(), users.authorPassword());
        authzJdbc.update(
                "insert into sys.cfg_number_rule(code,name,segments,enabled) values('EQUIP_CHANGE','设备变动',cast(? as jsonb),true) on conflict(code) do nothing",
                "[{\"type\":\"TEXT\",\"value\":\"BD-\"},{\"type\":\"DATE\",\"format\":\"yyyy\"},{\"type\":\"TEXT\",\"value\":\"-\"},{\"type\":\"SEQ\",\"width\":4,\"reset\":\"YEAR\"}]");
        UUID tag = location(),
                old = device(installationChange("REMOVE", tag, null)),
                spare = equipment(users.authorOrgId());
        return requestPair(old, spare, tag);
    }

    Pair requestPair(UUID old, UUID spare, UUID tag) throws Exception {
        var result =
                mockMvc.perform(
                                post(REPL)
                                        .session(session)
                                        .with(csrf())
                                        .contentType("application/json")
                                        .content(
                                                objectMapper.writeValueAsString(
                                                        Map.of(
                                                                "originalId",
                                                                old,
                                                                "replacementId",
                                                                spare,
                                                                "locationId",
                                                                tag,
                                                                "originalVersion",
                                                                0,
                                                                "replacementVersion",
                                                                0,
                                                                "reason",
                                                                "故障替换"))))
                        .andExpect(status().isCreated())
                        .andReturn()
                        .getResponse();
        var json = objectMapper.readTree(result.getContentAsString());
        return new Pair(
                UUID.fromString(json.path("removeId").asText()),
                UUID.fromString(json.path("installId").asText()),
                old,
                spare,
                tag);
    }

    void allow(UUID leg) throws Exception {
        action(leg, "submit", "{\"version\":0}").andExpect(status().isOk());
        var reviewer = login(users.approverUsername(), users.approverPassword());
        approve(reviewer, pendingTaskId(users.approverUserId()));
        org.awaitility.Awaitility.await()
                .atMost(java.time.Duration.ofSeconds(10))
                .until(() -> pendingTaskId(users.approverUserId()) != null);
        approve(reviewer, pendingTaskId(users.approverUserId()));
        org.awaitility.Awaitility.await()
                .atMost(java.time.Duration.ofSeconds(10))
                .untilAsserted(() -> assertThat(statusOf(leg)).isEqualTo("APPROVED"));
    }

    org.springframework.test.web.servlet.ResultActions replace(Pair p, String time)
            throws Exception {
        return mockMvc.perform(
                post(REPL + "/{id}/actions/execute", p.out)
                        .session(session)
                        .with(csrf())
                        .contentType("application/json")
                        .content(
                                objectMapper.writeValueAsString(
                                        Map.of(
                                                "removeVersion",
                                                2,
                                                "installVersion",
                                                2,
                                                "executedAt",
                                                time))));
    }

    UUID current(UUID tag) {
        return authzJdbc.queryForObject(
                "select equipment_id from asset.install_hist where location_id=? and removed_at is null",
                UUID.class,
                tag);
    }

    @Test
    @DisplayName("AC-ASSET-003 同刻换装须两项获批，禁止单边执行和重复写入")
    void pairedReplacement() throws Exception {
        var p = pair();
        allow(p.out);
        replace(p, AT).andExpect(status().isConflict());
        allow(p.in);
        action(p.out, "execute", "{\"version\":2,\"executedAt\":\"" + AT + "\"}")
                .andExpect(status().isConflict());
        assertThat(current(p.tag)).isEqualTo(p.old);
        replace(p, AT).andExpect(status().isOk()).andExpect(jsonPath("$.completed").value(true));
        replace(p, AT).andExpect(status().isOk());
        replace(p, "2020-01-03T00:00:00Z").andExpect(status().isConflict());
        assertThat(current(p.tag)).isEqualTo(p.spare);
        assertThat(count("select count(*) from asset.install_hist where location_id=?", p.tag))
                .isEqualTo(2);
        assertThat(executedAtOf(p.out)).isEqualTo(executedAtOf(p.in));
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from asset.install_hist where equipment_id=? and removed_at=?",
                                Long.class,
                                p.old,
                                OffsetDateTime.parse(AT)))
                .isOne();
    }

    @Test
    @DisplayName("AC-ASSET-003 替换设备版本漂移拒绝，原安装保持")
    void pairedDrift() throws Exception {
        var p = pair();
        allow(p.out);
        allow(p.in);
        authzJdbc.update("update asset.equipment set version=version+1 where id=?", p.spare);
        replace(p, AT).andExpect(status().isConflict());
        assertThat(current(p.tag)).isEqualTo(p.old);
        assertThat(statusOf(p.out)).isEqualTo("APPROVED");
    }

    @Test
    @DisplayName("AC-ASSET-003 新安装因历史冲突失败，拆下记录、事件、回执全部回滚")
    void pairedRollback() throws Exception {
        var p = pair();
        allow(p.out);
        allow(p.in);
        authzJdbc.update(
                "insert into asset.install_hist(equipment_id,location_id,installed_at,removed_at) values(?,?,'2020-01-02T01:00Z','2020-01-02T02:00Z')",
                p.spare,
                location());
        replace(p, AT).andExpect(status().isConflict());
        assertThat(current(p.tag)).isEqualTo(p.old);
        assertThat(statusOf(p.out)).isEqualTo("APPROVED");
        assertThat(count("select count(*) from asset.equipment_event where equipment_id=?", p.old))
                .isZero();
        assertThat(
                        count(
                                "select count(*) from asset.equipment_change_action where change_id=?",
                                p.out))
                .isZero();
    }

    @org.springframework.beans.factory.annotation.Autowired
    com.plant.eam.asset.api.EquipmentOccurrenceApi occurrences;

    @Test
    @DisplayName("AC-ASSET-003 换装并发同号同输入只生效一次，零点边界按原安装核对")
    void pairedConcurrent() throws Exception {
        var p = pair();
        allow(p.out);
        allow(p.in);
        var barrier = new java.util.concurrent.CyclicBarrier(2);
        String midnight = "2020-01-02T00:00:00+08:00";
        java.util.concurrent.Callable<Integer> call =
                () -> {
                    barrier.await(10, java.util.concurrent.TimeUnit.SECONDS);
                    return replace(p, midnight).andReturn().getResponse().getStatus();
                };
        try (var pool = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var a = pool.submit(call);
            var b = pool.submit(call);
            assertThat(List.of(a.get(), b.get())).containsExactly(200, 200);
        }
        assertThat(current(p.tag)).isEqualTo(p.spare);
        assertThat(
                        count(
                                "select count(*) from asset.equipment_change_action where change_id=?",
                                p.out))
                .isOne();
        assertThat(
                        count(
                                "select count(*) from asset.equipment_change_action where change_id=?",
                                p.in))
                .isOne();
        var at = OffsetDateTime.parse(midnight);
        directIdentity();
        try {
            assertThat(occurrences.require(p.old, p.tag, at.minusMinutes(1)).equipmentId())
                    .isEqualTo(p.old);
            assertThat(occurrences.require(p.spare, p.tag, at).equipmentId()).isEqualTo(p.spare);
            org.assertj.core.api.Assertions.assertThatThrownBy(
                            () -> occurrences.require(p.old, p.tag, at))
                    .isInstanceOf(com.plant.eam.common.api.BizException.class);
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    @Test
    @DisplayName("AC-ASSET-003 双项批准后撤销执行权不得变更实物")
    void pairedRevoke() throws Exception {
        var p = pair();
        allow(p.out);
        allow(p.in);
        authzJdbc.update(
                "delete from sys.auth_role_permission where role_id=? and permission_code='asset:change:execute'",
                role);
        refreshAuthorization();
        replace(p, AT).andExpect(status().isForbidden());
        assertThat(current(p.tag)).isEqualTo(p.old);
        assertThat(statusOf(p.in)).isEqualTo("APPROVED");
    }

    @Test
    @DisplayName("AC-ASSET-003 不同申请并发争位或争替换件，败方不拆不装")
    void pairedContested() throws Exception {
        var p = pair();
        var otherTag = location();
        var otherOld = device(installationChange("REMOVE", otherTag, null));
        var b = requestPair(otherOld, p.spare, otherTag);
        var c = requestPair(p.old, equipment(users.authorOrgId()), p.tag);
        for (Pair x : List.of(p, b, c)) {
            allow(x.out);
            allow(x.in);
        }
        var barrier = new java.util.concurrent.CyclicBarrier(2);
        try (var pool = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var results =
                    List.of(p, b).stream()
                            .map(
                                    x ->
                                            pool.submit(
                                                    () -> {
                                                        barrier.await(
                                                                10,
                                                                java.util.concurrent.TimeUnit
                                                                        .SECONDS);
                                                        return replace(x, AT)
                                                                .andReturn()
                                                                .getResponse()
                                                                .getStatus();
                                                    }))
                            .toList();
            assertThat(List.of(results.get(0).get(), results.get(1).get()))
                    .containsExactlyInAnyOrder(200, 409);
        }
        var lost = current(p.tag).equals(p.old) ? p : b;
        assertThat(current(lost.tag)).isEqualTo(lost.old);
        assertThat(statusOf(lost.out)).isEqualTo("APPROVED");
        assertThat(
                        count(
                                "select count(*) from asset.install_hist where equipment_id=? and removed_at is null",
                                p.spare))
                .isOne();
        if (lost == b) replace(c, AT).andExpect(status().isConflict());
        else {
            var d = requestPair(p.old, equipment(users.authorOrgId()), p.tag);
            allow(d.out);
            allow(d.in);
            replace(c, AT).andExpect(status().isOk());
            replace(d, AT).andExpect(status().isConflict());
        }
    }
}
