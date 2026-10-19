package com.plant.eam.asset.scenario;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.plant.eam.authz.support.AuthzScenarioSupport;
import com.plant.eam.support.DemoIntegrationTest;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.*;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.transaction.annotation.Transactional;

@DemoIntegrationTest
@Transactional
@DisplayName("AC-ASSET-001 位置维护与移动真实HTTP；停用缺提供方拒绝")
class AC_ASSET_001_LocationMaintenanceTest extends AuthzScenarioSupport {
    DemoUsers user;
    MockHttpSession session;

    @BeforeEach
    void prepare() throws Exception {
        user = createDemoUsers();
        UUID role = authorRoleId(user);
        for (String p :
                new String[] {"asset:location:view", "asset:location:edit", "asset:location:owner"})
            authzJdbc.update(
                    "insert into sys.auth_role_permission(role_id,permission_code) values(?,?)",
                    role,
                    p);
        authzJdbc.update(
                "insert into sys.auth_scope_rule(id,role_id,access,doc_types,org_scope,specialty_scope,domain_scope,version) values(?,?,'WRITE',ARRAY['ASSET_LOCATION']::varchar(40)[],'ALL','ALL','ALL',0)",
                UUID.randomUUID(),
                role);
        session = login(user.authorUsername(), user.authorPassword());
    }

    UUID create(UUID parent, String type, String tag) throws Exception {
        var data = new java.util.LinkedHashMap<String, Object>();
        data.put("code", UUID.randomUUID().toString().substring(0, 20));
        data.put("name", "维护测试");
        data.put("nodeType", type);
        data.put("parentId", parent);
        data.put("ownerOrgId", parent == null ? user.authorOrgId() : null);
        data.put("tagNo", tag);
        data.put("tagSource", "DESIGN");
        data.put("sort", 0);
        data.put("inspectionPoint", false);
        var response =
                mockMvc.perform(
                                post("/api/v1/asset/locations")
                                        .session(session)
                                        .with(csrf())
                                        .contentType("application/json")
                                        .content(objectMapper.writeValueAsString(data)))
                        .andExpect(status().isCreated())
                        .andReturn();
        return UUID.fromString(
                objectMapper
                        .readTree(response.getResponse().getContentAsString())
                        .path("id")
                        .asText());
    }

    @Test
    void enableRejectsHistoricalLocationWhoseOwnerIsDisabledWithoutChangingIt() throws Exception {
        UUID owner = UUID.randomUUID(), location = UUID.randomUUID();
        // Q-435：已停用位置允许保留历史属地；重新启用必须实时验证该组织。
        authzJdbc.update(
                "insert into sys.org_unit(id,path,depth,code,name,type_code,status) select ?,?,1,?,'停用历史属地',type_code,'DISABLED' from sys.org_unit where id=?",
                owner,
                "/" + owner + "/",
                owner.toString().substring(0, 20),
                user.authorOrgId());
        authzJdbc.update(
                "insert into asset.location(id,path,depth,node_type,code,name,owner_org_id,effective_owner_org_id,status) values(?,?,1,'AREA',?,'历史停用位置',?,?,'DISABLED')",
                location,
                "/" + location + "/",
                location.toString().substring(0, 20),
                owner,
                owner);
        mockMvc.perform(
                        post("/api/v1/asset/locations/{id}/actions/enable", location)
                                .session(session)
                                .with(csrf())
                                .contentType("application/json")
                                .content(
                                        objectMapper.writeValueAsString(
                                                Map.of("version", 0, "reason", "启用检查"))))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("COMMON-422"));
        assertThat(
                        authzJdbc.queryForObject(
                                "select status from asset.location where id=?",
                                String.class,
                                location))
                .isEqualTo("DISABLED");
        assertThat(
                        authzJdbc.queryForObject(
                                "select version from asset.location where id=?",
                                Integer.class,
                                location))
                .isZero();
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.aud_log where doc_id=?",
                                Long.class,
                                location))
                .isZero();
    }

    @Test
    void createsAndMovesFullSubtreeAndRejectsCycle() throws Exception {
        UUID site = create(null, "SITE", null),
                first = create(site, "UNIT", null),
                second = create(site, "UNIT", null),
                area = create(first, "AREA", null);
        UUID tag =
                create(
                        area,
                        "TAG",
                        "P-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase());
        mockMvc.perform(
                        post("/api/v1/asset/locations/{id}/actions/move", area)
                                .session(session)
                                .with(csrf())
                                .contentType("application/json")
                                .content(
                                        objectMapper.writeValueAsString(
                                                Map.of(
                                                        "version",
                                                        0,
                                                        "parentId",
                                                        second,
                                                        "reason",
                                                        "移至另一装置"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.unitId").value(second.toString()));
        mockMvc.perform(get("/api/v1/asset/locations/{id}", tag).session(session))
                .andExpect(jsonPath("$.unitId").value(second.toString()))
                .andExpect(jsonPath("$.version").value(1));
        mockMvc.perform(
                        post("/api/v1/asset/locations/{id}/actions/move", second)
                                .session(session)
                                .with(csrf())
                                .contentType("application/json")
                                .content(
                                        objectMapper.writeValueAsString(
                                                Map.of(
                                                        "version",
                                                        0,
                                                        "parentId",
                                                        tag,
                                                        "reason",
                                                        "拒绝成环"))))
                .andExpect(status().isConflict());
    }

    @Test
    void rejectsDisableWithoutUsageProviderAndEnableRequiresDisabledState() throws Exception {
        UUID root = create(null, "SITE", null);
        mockMvc.perform(
                        post("/api/v1/asset/locations/{id}/actions/disable", root)
                                .session(session)
                                .with(csrf())
                                .contentType("application/json")
                                .content("{\"version\":0,\"reason\":\"没有可信占用提供方\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ASSET-007"));
        mockMvc.perform(
                        post("/api/v1/asset/locations/{id}/actions/enable", root)
                                .session(session)
                                .with(csrf())
                                .contentType("application/json")
                                .content("{\"version\":0,\"reason\":\"已启用\"}"))
                .andExpect(status().isConflict());
        assertThat(
                        authzJdbc.queryForObject(
                                "select status from asset.location where id=?", String.class, root))
                .isEqualTo("ACTIVE");
    }

    @Test
    void createsGroupUsingDatabaseDefaultAndRejectsCrossUnitMove() throws Exception {
        UUID root = create(null, "SITE", null),
                unit = create(root, "UNIT", null),
                other = create(root, "UNIT", null);
        UUID tag =
                create(
                        unit,
                        "TAG",
                        "P-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase());
        var response =
                mockMvc.perform(
                                post("/api/v1/asset/position-groups")
                                        .session(session)
                                        .with(csrf())
                                        .contentType("application/json")
                                        .content(
                                                objectMapper.writeValueAsString(
                                                        Map.of(
                                                                "code",
                                                                UUID.randomUUID().toString(),
                                                                "name",
                                                                "主备组",
                                                                "unitId",
                                                                unit))))
                        .andExpect(status().isCreated())
                        .andExpect(jsonPath("$.maxParallelMaint").value(1))
                        .andReturn();
        UUID group =
                UUID.fromString(
                        objectMapper
                                .readTree(response.getResponse().getContentAsString())
                                .path("id")
                                .asText());
        String tagNo =
                authzJdbc.queryForObject(
                        "select tag_no from asset.location where id=?", String.class, tag);
        mockMvc.perform(
                        put("/api/v1/asset/locations/{id}", tag)
                                .session(session)
                                .with(csrf())
                                .contentType("application/json")
                                .content(
                                        objectMapper.writeValueAsString(
                                                Map.of(
                                                        "version",
                                                        0,
                                                        "name",
                                                        "维护后",
                                                        "tagNo",
                                                        tagNo,
                                                        "tagSource",
                                                        "DESIGN",
                                                        "positionGroupId",
                                                        group,
                                                        "inspectionPoint",
                                                        false,
                                                        "sort",
                                                        0))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(1));
        mockMvc.perform(
                        post("/api/v1/asset/locations/{id}/actions/move", tag)
                                .session(session)
                                .with(csrf())
                                .contentType("application/json")
                                .content(
                                        objectMapper.writeValueAsString(
                                                Map.of(
                                                        "version",
                                                        1,
                                                        "parentId",
                                                        other,
                                                        "reason",
                                                        "拒绝跨组装置"))))
                .andExpect(status().isConflict());
        assertThat(
                        authzJdbc.queryForObject(
                                "select unit_id from asset.location where id=?", UUID.class, tag))
                .isEqualTo(unit);
    }

    @Test
    void enablesRetainedDisabledFixtureAndReturnsServerActions() throws Exception {
        UUID root = create(null, "SITE", null);
        // 一次性PG停用状态夹具；不冒充生产停用提供方验收。
        authzJdbc.update("update asset.location set status='DISABLED' where id=?", root);
        mockMvc.perform(get("/api/v1/asset/locations/{id}", root).session(session))
                .andExpect(jsonPath("$.availableActions[0].code").value("enable"));
        mockMvc.perform(
                        post("/api/v1/asset/locations/{id}/actions/enable", root)
                                .session(session)
                                .with(csrf())
                                .contentType("application/json")
                                .content("{\"version\":0,\"reason\":\"恢复位置\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACTIVE"))
                .andExpect(jsonPath("$.version").value(1));
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from asset.location where id=?", Long.class, root))
                .isEqualTo(1L);
    }

    @Test
    void rejectsMoveToParentOutsideRealWriteScope() throws Exception {
        UUID foreign = create(null, "SITE", null);
        var limited = createDemoUsers();
        UUID role = authorRoleId(limited);
        for (String p : new String[] {"asset:location:view", "asset:location:edit"})
            authzJdbc.update(
                    "insert into sys.auth_role_permission(role_id,permission_code) values(?,?)",
                    role,
                    p);
        authzJdbc.update(
                "insert into sys.auth_scope_rule(id,role_id,access,doc_types,org_scope,specialty_scope,domain_scope,version) values(?,?,'WRITE',ARRAY['ASSET_LOCATION']::varchar(40)[],'SELF_ORG','ALL','ALL',0)",
                UUID.randomUUID(),
                role);
        user = limited;
        session = login(limited.authorUsername(), limited.authorPassword());
        UUID own = create(null, "SITE", null);
        mockMvc.perform(
                        post("/api/v1/asset/locations/{id}/actions/move", own)
                                .session(session)
                                .with(csrf())
                                .contentType("application/json")
                                .content(
                                        objectMapper.writeValueAsString(
                                                Map.of(
                                                        "version",
                                                        0,
                                                        "parentId",
                                                        foreign,
                                                        "reason",
                                                        "拒绝跨范围"))))
                .andExpect(status().isNotFound());
        assertThat(
                        authzJdbc.queryForObject(
                                "select parent_id from asset.location where id=?", UUID.class, own))
                .isNull();
    }
}
