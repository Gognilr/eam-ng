package com.plant.eam.asset.scenario;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.plant.eam.asset.api.EquipmentApi;
import com.plant.eam.authz.support.AuthzScenarioSupport;
import com.plant.eam.common.api.BizException;
import com.plant.eam.support.DemoIntegrationTest;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.annotation.Transactional;

@DemoIntegrationTest
@Transactional
@DisplayName("AC-ASSET-003 设备基础读取的真实IAM/EQUIPMENT范围；安装动作另验")
class AC_ASSET_003_EquipmentHttpScopeTest extends AuthzScenarioSupport {
    @Test
    void readsOriginalArchiveWithoutApplyingCurrentTemplate() throws Exception {
        var user = createDemoUsers();
        permissions(user);
        scope(user, "D-A", "S-A");
        UUID id = equipment("EQ0000001", "D-A", "S-A", "SCRAPPED");
        UUID template = UUID.randomUUID(), oldVersion = UUID.randomUUID();
        authzJdbc.update(
                "insert into sys.attr_template(id,code,name,target_kind,target_ref,enabled) values(?,?,'历史档案模板','EQUIP_CLASS',?,false)",
                template,
                "ARCH_" + template,
                UUID.randomUUID().toString());
        authzJdbc.update(
                "insert into sys.attr_template_version(id,template_id,version_no,status,definition) values(?,?,1,'RETIRED',cast(? as jsonb))",
                oldVersion,
                template,
                "{\"fields\":[]}");
        authzJdbc.update(
                "update asset.equipment set serial_no='SN-OLD',manufacture_date='2020-01-02',commission_date='2020-03-04',attrs=cast(? as jsonb),attr_version_id=?,special_equipment=true,se_kind_code='TEST_KIND',se_catalog_code='TEST_CATALOG',fin_asset_no='FIN-OLD',dynamic_seal_count=2,static_seal_count=3,usage_block_reason='历史禁用原因',running=false,cumulative_runtime_hours=123.4,remark='历史备注' where id=?",
                "{\"historicOnly\":12,\"unknownOldField\":\"保留\"}",
                oldVersion,
                id);
        var session = login(user.authorUsername(), user.authorPassword());
        mockMvc.perform(get("/api/v1/asset/equipments/{id}", id).session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(id.toString()))
                .andExpect(jsonPath("$.serialNo").value("SN-OLD"))
                .andExpect(jsonPath("$.manufactureDate").value("2020-01-02"))
                .andExpect(jsonPath("$.commissionDate").value("2020-03-04"))
                .andExpect(jsonPath("$.attrs.historicOnly").value(12))
                .andExpect(jsonPath("$.attrs.unknownOldField").value("保留"))
                .andExpect(jsonPath("$.attrVersionId").value(oldVersion.toString()))
                .andExpect(jsonPath("$.seKindCode").value("TEST_KIND"))
                .andExpect(jsonPath("$.seCatalogCode").value("TEST_CATALOG"))
                .andExpect(jsonPath("$.finAssetNo").value("FIN-OLD"))
                .andExpect(jsonPath("$.dynamicSealCount").value(2))
                .andExpect(jsonPath("$.staticSealCount").value(3))
                .andExpect(jsonPath("$.cumulativeRuntimeHours").value(123.4))
                .andExpect(jsonPath("$.remark").value("历史备注"))
                .andExpect(jsonPath("$.availableActions").isEmpty());
    }

    @Autowired EquipmentApi equipmentApi;

    @Test
    void locatesByCodeAndInstallationUsingRealEquipmentScope() throws Exception {
        var user = createDemoUsers();
        permissions(user);
        scope(user, "D-A", "S-A");
        UUID own = equipment("EQ0000001", "D-A", "S-A", "SCRAPPED");
        equipment("EQ0000002", "D-B", "S-A", "RUNNING");
        UUID location =
                authzJdbc.queryForObject(
                        "insert into asset.location(code,name,node_type,path,depth) values(?,'定位测试位置','SITE',?,1) returning id",
                        UUID.class,
                        UUID.randomUUID().toString().substring(0, 20),
                        "/lookup/");
        authzJdbc.update("update asset.equipment set location_id=? where id=?", location, own);
        var session = login(user.authorUsername(), user.authorPassword());
        SecurityContextHolder.setContext(
                (SecurityContext) session.getAttribute("SPRING_SECURITY_CONTEXT"));
        try {
            assertThat(equipmentApi.byCode("EQ0000001"))
                    .hasValueSatisfying(row -> assertThat(row.id()).isEqualTo(own));
            assertThat(equipmentApi.installedAt(location))
                    .hasValueSatisfying(row -> assertThat(row.id()).isEqualTo(own));
            assertThat(equipmentApi.byCode("EQ9999999")).isEmpty();
            assertThat(equipmentApi.installedAt(UUID.randomUUID())).isEmpty();
            assertThatThrownBy(() -> equipmentApi.byCode(" "))
                    .isInstanceOfSatisfying(
                            BizException.class, e -> assertThat(e.status().value()).isEqualTo(400));
            assertThatThrownBy(() -> equipmentApi.installedAt(null))
                    .isInstanceOfSatisfying(
                            BizException.class, e -> assertThat(e.status().value()).isEqualTo(400));
            assertThatThrownBy(() -> equipmentApi.byCode("EQ0000002"))
                    .isInstanceOfSatisfying(
                            BizException.class,
                            error -> assertThat(error.status().value()).isEqualTo(404));
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    @Test
    void unknownLookupStillRequiresEquipmentPermission() throws Exception {
        var user = createDemoUsers();
        scope(user, "D-A", "S-A");
        var session = login(user.authorUsername(), user.authorPassword());
        SecurityContextHolder.setContext(
                (SecurityContext) session.getAttribute("SPRING_SECURITY_CONTEXT"));
        try {
            assertThatThrownBy(() -> equipmentApi.byCode("EQ9999999"))
                    .isInstanceOfSatisfying(
                            BizException.class, e -> assertThat(e.status().value()).isEqualTo(403));
            assertThatThrownBy(() -> equipmentApi.installedAt(UUID.randomUUID()))
                    .isInstanceOfSatisfying(
                            BizException.class, e -> assertThat(e.status().value()).isEqualTo(403));
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    @Test
    void paginatesOnlyVisibleHistoryWithStableCodeOrder() throws Exception {
        var user = createDemoUsers();
        permissions(user);
        scope(user, "D-A", "S-A");
        scope(user, "D-B", "S-B");
        UUID second = equipment("EQ0000002", "D-A", "S-A", "RUNNING");
        UUID first = equipment("EQ0000001", "D-A", "S-A", "SCRAPPED");
        equipment("EQ0000003", "D-A", "S-B", "RUNNING");
        var session = login(user.authorUsername(), user.authorPassword());
        mockMvc.perform(get("/api/v1/asset/equipments").param("size", "1").session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(2))
                .andExpect(jsonPath("$.page").value(1))
                .andExpect(jsonPath("$.size").value(1))
                .andExpect(jsonPath("$.items[0].id").value(first.toString()))
                .andExpect(jsonPath("$.items[0].useStatus").value("SCRAPPED"));
        mockMvc.perform(
                        get("/api/v1/asset/equipments")
                                .param("size", "1")
                                .param("page", "2")
                                .session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(2))
                .andExpect(jsonPath("$.items[0].id").value(second.toString()));
        mockMvc.perform(
                        get("/api/v1/asset/equipments")
                                .param("size", "1")
                                .param("page", "3")
                                .session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(2))
                .andExpect(jsonPath("$.items").isEmpty());
    }

    @Test
    void emptyScopeIsEmptyAndPaginationMustBeValid() throws Exception {
        var user = createDemoUsers();
        permissions(user);
        equipment("EQ0000001", "D-A", "S-A", "RUNNING");
        var session = login(user.authorUsername(), user.authorPassword());
        mockMvc.perform(get("/api/v1/asset/equipments").session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(0))
                .andExpect(jsonPath("$.items").isEmpty());
        mockMvc.perform(get("/api/v1/asset/equipments").param("page", "0").session(session))
                .andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/v1/asset/equipments").param("size", "501").session(session))
                .andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/v1/asset/equipments").param("size", "0").session(session))
                .andExpect(status().isBadRequest());
    }

    void permissions(DemoUsers user) {
        authzJdbc.update(
                "insert into sys.auth_role_permission(role_id,permission_code) values(?,'asset:equipment:view')",
                authorRoleId(user));
    }

    void scope(DemoUsers user, String domain, String specialty) {
        authzJdbc.update(
                "insert into sys.auth_scope_rule(id,role_id,access,doc_types,org_scope,specialty_scope,specialty_codes,domain_scope,domain_codes,version) values(?,?,'READ',ARRAY['EQUIPMENT']::varchar(40)[],'ALL','SPECIFIED',ARRAY[?]::varchar(32)[],'SPECIFIED',ARRAY[?]::varchar(32)[],0)",
                UUID.randomUUID(),
                authorRoleId(user),
                specialty,
                domain);
    }

    UUID equipment(String code, String domain, String specialty, String status) {
        UUID classification = UUID.randomUUID(), id = UUID.randomUUID();
        authzJdbc.update(
                "insert into asset.equip_class(id,path,level,code,name,domain_code,specialty_code) values(?,?,1,?,'读取测试分类',?,?)",
                classification,
                "/" + classification + "/",
                classification.toString(),
                domain,
                specialty);
        authzJdbc.update(
                "insert into asset.equipment(id,equip_code,name,class_id,specialty_code,domain_code,use_status,tech_status,version) values(?,?,'历史设备',?,?,?,?,'DEFECTIVE',7)",
                id,
                code,
                classification,
                specialty,
                domain,
                status);
        return id;
    }

    @Test
    void readsOwnedHistoricalEquipment() throws Exception {
        var user = createDemoUsers();
        permissions(user);
        scope(user, "D-A", "S-A");
        UUID id = equipment("EQ0000001", "D-A", "S-A", "SCRAPPED");
        var session = login(user.authorUsername(), user.authorPassword());
        mockMvc.perform(get("/api/v1/asset/equipments/{id}", id).session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(id.toString()))
                .andExpect(jsonPath("$.equipCode").value("EQ0000001"))
                .andExpect(jsonPath("$.useStatus").value("SCRAPPED"))
                .andExpect(jsonPath("$.techStatus").value("DEFECTIVE"))
                .andExpect(jsonPath("$.version").value(7))
                .andExpect(jsonPath("$.availableActions").isEmpty());
    }

    @Test
    void doesNotCombineDomainAndSpecialtyFromDifferentGrants() throws Exception {
        var user = createDemoUsers();
        permissions(user);
        scope(user, "D-A", "S-A");
        scope(user, "D-B", "S-B");
        UUID id = equipment("EQ0000001", "D-A", "S-B", "RUNNING");
        var session = login(user.authorUsername(), user.authorPassword());
        mockMvc.perform(get("/api/v1/asset/equipments/{id}", id).session(session))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/v1/asset/equipments/{id}", UUID.randomUUID()).session(session))
                .andExpect(status().isNotFound());
    }

    @Test
    void readRequiresEquipmentPermission() throws Exception {
        var user = createDemoUsers();
        scope(user, "D-A", "S-A");
        UUID id = equipment("EQ0000001", "D-A", "S-A", "RUNNING");
        var session = login(user.authorUsername(), user.authorPassword());
        mockMvc.perform(get("/api/v1/asset/equipments/{id}", id).session(session))
                .andExpect(status().isForbidden());
    }

    @Test
    void organizationIsMatchedWithinTheSameThreeDimensionalGrant() throws Exception {
        var user = createDemoUsers();
        var other = createDemoUsers();
        permissions(user);
        scope(user, "D-A", "S-A");
        scope(user, "D-B", "S-A");
        UUID ownOrg = organizationId(user.authorUserId()),
                otherOrg = organizationId(other.authorUserId());
        authzJdbc.update(
                "update sys.auth_scope_rule set org_scope='SPECIFIED',org_ids=ARRAY[?]::uuid[] where role_id=? and doc_types @> ARRAY['EQUIPMENT']::varchar(40)[] and domain_codes @> ARRAY['D-A']::varchar(32)[]",
                ownOrg,
                authorRoleId(user));
        authzJdbc.update(
                "update sys.auth_scope_rule set org_scope='SPECIFIED',org_ids=ARRAY[?]::uuid[] where role_id=? and doc_types @> ARRAY['EQUIPMENT']::varchar(40)[] and domain_codes @> ARRAY['D-B']::varchar(32)[]",
                otherOrg,
                authorRoleId(user));
        UUID allowed = equipment("EQ0000001", "D-A", "S-A", "RUNNING");
        UUID crossed = equipment("EQ0000002", "D-B", "S-A", "RUNNING");
        authzJdbc.update(
                "update asset.equipment set owner_org_id=? where id in (?,?)",
                ownOrg,
                allowed,
                crossed);
        var session = login(user.authorUsername(), user.authorPassword());
        mockMvc.perform(get("/api/v1/asset/equipments/{id}", allowed).session(session))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/asset/equipments/{id}", crossed).session(session))
                .andExpect(status().isNotFound());
    }

    @Test
    void realScopeManagementRevocationAndPermissionRemovalDenySameSession() throws Exception {
        var user = createDemoUsers();
        permissions(user);
        authzJdbc.update(
                "insert into sys.auth_role_permission(role_id,permission_code) values(?,'sys:role:edit')",
                authorRoleId(user));
        scope(user, "D-A", "S-A");
        UUID id = equipment("EQ0000001", "D-A", "S-A", "RUNNING");
        var session = login(user.authorUsername(), user.authorPassword());
        mockMvc.perform(get("/api/v1/asset/equipments/{id}", id).session(session))
                .andExpect(status().isOk());
        UUID rule =
                authzJdbc.queryForObject(
                        "select id from sys.auth_scope_rule where role_id=? and doc_types @> ARRAY['EQUIPMENT']::varchar(40)[]",
                        UUID.class,
                        authorRoleId(user));
        mockMvc.perform(
                        delete(
                                        "/api/v1/authz/roles/{id}/scope-rules/{ruleId}",
                                        authorRoleId(user),
                                        rule)
                                .param("version", "0")
                                .session(session)
                                .with(csrf()))
                .andExpect(status().isNoContent());
        mockMvc.perform(get("/api/v1/asset/equipments/{id}", id).session(session))
                .andExpect(status().isNotFound());
        authzJdbc.update(
                "delete from sys.auth_role_permission where role_id=? and permission_code='asset:equipment:view'",
                authorRoleId(user));
        mockMvc.perform(get("/api/v1/asset/equipments/{id}", id).session(session))
                .andExpect(status().isForbidden());
    }
}
