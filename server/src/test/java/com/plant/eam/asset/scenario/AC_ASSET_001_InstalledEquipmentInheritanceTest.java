package com.plant.eam.asset.scenario;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.plant.eam.audit.api.AuditApi;
import com.plant.eam.authz.support.AuthzScenarioSupport;
import com.plant.eam.support.DemoIntegrationTest;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@DemoIntegrationTest
@Transactional
@DisplayName("AC-ASSET-001 位置HTTP与已安装设备派生字段同步；真实IAM/嵌入PG，安装入口另验")
class AC_ASSET_001_InstalledEquipmentInheritanceTest extends AuthzScenarioSupport {
    @MockitoSpyBean(name = "auditHashService")
    AuditApi audit;

    static final AtomicInteger equipmentSequence = new AtomicInteger();
    UUID owner,
            overridden,
            nextOwner,
            root,
            firstUnit,
            secondUnit,
            tag,
            overrideTag,
            inheritedEquipment,
            overriddenEquipment,
            detached;
    MockHttpSession session;

    @BeforeEach
    void prepare() throws Exception {
        var user = createDemoUsers();
        owner = user.authorOrgId();
        overridden = createDemoUsers().authorOrgId();
        nextOwner = createDemoUsers().authorOrgId();
        for (String permission :
                new String[] {"asset:location:view", "asset:location:owner", "asset:location:edit"})
            authzJdbc.update(
                    "insert into sys.auth_role_permission(role_id,permission_code) values(?,?)",
                    authorRoleId(user),
                    permission);
        authzJdbc.update(
                "insert into sys.auth_scope_rule(id,role_id,access,doc_types,org_scope,specialty_scope,domain_scope,version) values(?,?,'WRITE',ARRAY['ASSET_LOCATION']::varchar(40)[],'ALL','ALL','ALL',0)",
                UUID.randomUUID(),
                authorRoleId(user));
        root = location(null, "SITE", owner, owner, null);
        firstUnit = location(root, "UNIT", null, owner, null);
        secondUnit = location(root, "UNIT", null, owner, null);
        tag = location(firstUnit, "TAG", null, owner, firstUnit);
        overrideTag = location(firstUnit, "TAG", overridden, overridden, firstUnit);
        inheritedEquipment = equipment(tag, owner, firstUnit);
        overriddenEquipment = equipment(overrideTag, overridden, firstUnit);
        detached = equipment(null, owner, null);
        session = login(user.authorUsername(), user.authorPassword());
    }

    UUID location(UUID parent, String type, UUID explicitOwner, UUID effective, UUID unit) {
        UUID id = UUID.randomUUID();
        String path =
                parent == null
                        ? "/"
                        : authzJdbc.queryForObject(
                                "select path from asset.location where id=?", String.class, parent);
        int depth =
                parent == null
                        ? 1
                        : authzJdbc.queryForObject(
                                        "select depth from asset.location where id=?",
                                        Integer.class,
                                        parent)
                                + 1;
        authzJdbc.update(
                "insert into asset.location(id,parent_id,path,depth,node_type,code,name,owner_org_id,effective_owner_org_id,unit_id,tag_no) values(?,?,?,?,?,?,'同步测试位置',?,?,?,?)",
                id,
                parent,
                path + id + "/",
                depth,
                type,
                id.toString().substring(0, 20),
                explicitOwner,
                effective,
                "UNIT".equals(type) ? id : unit,
                "TAG".equals(type)
                        ? "TEST-" + id.toString().substring(0, 8).toUpperCase(Locale.ROOT)
                        : null);
        return id;
    }

    UUID equipment(UUID location, UUID organization, UUID unit) {
        UUID classification = UUID.randomUUID(), id = UUID.randomUUID();
        authzJdbc.update(
                "insert into asset.equip_class(id,path,level,code,name,domain_code,specialty_code) values(?,?,1,?,'同步测试分类','OTHER_DOMAIN','OTHER_SPECIALTY')",
                classification,
                "/" + classification + "/",
                classification.toString());
        authzJdbc.update(
                "insert into asset.equipment(id,equip_code,name,class_id,specialty_code,domain_code,location_id,owner_org_id,unit_id,use_status,attrs) values(?,?,'已安装历史设备',?,'OTHER_SPECIALTY','OTHER_DOMAIN',?,?,?,'IDLE',cast(? as jsonb))",
                id,
                String.format(Locale.ROOT, "EQ%07d", equipmentSequence.incrementAndGet()),
                classification,
                location,
                organization,
                unit,
                "{\"historic\":\"保留\"}");
        return id;
    }

    @Test
    void ownerChangePreservesOverridesAndDetachedEquipment() throws Exception {
        long sync =
                authzJdbc.queryForObject(
                        "select sync_seq from asset.equipment where id=?",
                        Long.class,
                        inheritedEquipment);
        mockMvc.perform(
                        post("/api/v1/asset/locations/{id}/actions/set-owner", root)
                                .session(session)
                                .with(csrf())
                                .contentType("application/json")
                                .content(
                                        objectMapper.writeValueAsString(
                                                Map.of(
                                                        "version",
                                                        0,
                                                        "ownerOrgId",
                                                        nextOwner,
                                                        "reason",
                                                        "调整属地"))))
                .andExpect(status().isOk());
        assertThat(
                        authzJdbc.queryForObject(
                                "select owner_org_id from asset.equipment where id=?",
                                UUID.class,
                                inheritedEquipment))
                .isEqualTo(nextOwner);
        assertThat(
                        authzJdbc.queryForObject(
                                "select owner_org_id from sys.srch_doc where doc_type='EQUIPMENT' and doc_id=? and enabled",
                                UUID.class,
                                inheritedEquipment))
                .isEqualTo(nextOwner);
        assertThat(
                        authzJdbc.queryForObject(
                                "select owner_org_id from asset.equipment where id=?",
                                UUID.class,
                                overriddenEquipment))
                .isEqualTo(overridden);
        assertThat(
                        authzJdbc.queryForObject(
                                "select owner_org_id from asset.equipment where id=?",
                                UUID.class,
                                detached))
                .isEqualTo(owner);
        assertThat(
                        authzJdbc.queryForObject(
                                "select version from asset.equipment where id=?",
                                Integer.class,
                                inheritedEquipment))
                .isEqualTo(1);
        assertThat(
                        authzJdbc.queryForObject(
                                "select version from asset.equipment where id=?",
                                Integer.class,
                                overriddenEquipment))
                .isZero();
        assertThat(
                        authzJdbc.queryForObject(
                                "select sync_seq from asset.equipment where id=?",
                                Long.class,
                                inheritedEquipment))
                .isGreaterThan(sync);
        assertThat(
                        authzJdbc.queryForObject(
                                "select attrs->>'historic' from asset.equipment where id=?",
                                String.class,
                                inheritedEquipment))
                .isEqualTo("保留");
    }

    @Test
    void sameOwnerMoveUpdatesUnitWithoutChangingStateOrOtherEquipment() throws Exception {
        mockMvc.perform(
                        post("/api/v1/asset/locations/{id}/actions/move", tag)
                                .session(session)
                                .with(csrf())
                                .contentType("application/json")
                                .content(
                                        objectMapper.writeValueAsString(
                                                Map.of(
                                                        "version",
                                                        0,
                                                        "parentId",
                                                        secondUnit,
                                                        "reason",
                                                        "跨装置移动"))))
                .andExpect(status().isOk());
        assertThat(
                        authzJdbc.queryForObject(
                                "select unit_id from asset.equipment where id=?",
                                UUID.class,
                                inheritedEquipment))
                .isEqualTo(secondUnit);
        assertThat(
                        authzJdbc.queryForObject(
                                "select owner_org_id from asset.equipment where id=?",
                                UUID.class,
                                inheritedEquipment))
                .isEqualTo(owner);
        assertThat(
                        authzJdbc.queryForObject(
                                "select use_status from asset.equipment where id=?",
                                String.class,
                                inheritedEquipment))
                .isEqualTo("IDLE");
        assertThat(
                        authzJdbc.queryForObject(
                                "select unit_id from asset.equipment where id=?",
                                UUID.class,
                                overriddenEquipment))
                .isEqualTo(firstUnit);
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void auditCallbackMismatchRollsBackPositionsEquipmentHistoryAndAudit() throws Exception {
        long audits =
                authzJdbc.queryForObject(
                        "select count(*) from sys.aud_log where module_code='asset'", Long.class);
        AuditApi target = org.springframework.test.util.AopTestUtils.getUltimateTargetObject(audit);
        doAnswer(
                        call -> {
                            Object result = call.callRealMethod();
                            authzJdbc.update(
                                    "update asset.equipment set owner_org_id=? where id=?",
                                    owner,
                                    inheritedEquipment);
                            return result;
                        })
                .when(target)
                .log(org.mockito.ArgumentMatchers.any());
        mockMvc.perform(
                        post("/api/v1/asset/locations/{id}/actions/set-owner", root)
                                .session(session)
                                .with(csrf())
                                .contentType("application/json")
                                .content(
                                        objectMapper.writeValueAsString(
                                                Map.of(
                                                        "version",
                                                        0,
                                                        "ownerOrgId",
                                                        nextOwner,
                                                        "reason",
                                                        "回滚校验"))))
                .andExpect(status().isConflict());
        assertThat(
                        authzJdbc.queryForObject(
                                "select effective_owner_org_id from asset.location where id=?",
                                UUID.class,
                                root))
                .isEqualTo(owner);
        assertThat(
                        authzJdbc.queryForObject(
                                "select version from asset.location where id=?",
                                Integer.class,
                                root))
                .isZero();
        assertThat(
                        authzJdbc.queryForObject(
                                "select owner_org_id from asset.equipment where id=?",
                                UUID.class,
                                inheritedEquipment))
                .isEqualTo(owner);
        assertThat(
                        authzJdbc.queryForObject(
                                "select version from asset.equipment where id=?",
                                Integer.class,
                                inheritedEquipment))
                .isZero();
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from asset.location_owner_hist where location_id=?",
                                Long.class,
                                root))
                .isZero();
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.aud_log where module_code='asset'",
                                Long.class))
                .isEqualTo(audits);
    }
}
