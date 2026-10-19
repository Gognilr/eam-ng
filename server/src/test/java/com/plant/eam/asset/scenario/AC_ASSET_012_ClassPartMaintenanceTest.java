package com.plant.eam.asset.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.plant.eam.asset.support.ClassificationCatalogFixtures;
import com.plant.eam.authz.support.AuthzScenarioSupport;
import com.plant.eam.support.DemoIntegrationTest;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.transaction.annotation.Transactional;

@DemoIntegrationTest
@Transactional
@DisplayName("AC-ASSET-012 部位维护真实身份与读写范围，嵌入PG")
class AC_ASSET_012_ClassPartMaintenanceTest extends AuthzScenarioSupport {
    record Fixture(UUID own, UUID foreign, UUID role, MockHttpSession session) {}

    Fixture fixture(boolean write) throws Exception {
        var user = createDemoUsers();
        UUID role = authorRoleId(user);
        authzJdbc.update(
                "insert into sys.auth_role_permission(role_id,permission_code) values(?,'asset:class:view'),(?,'asset:class:edit')",
                role,
                role);
        authzJdbc.update(
                "insert into sys.auth_scope_rule(id,role_id,access,doc_types,org_scope,specialty_scope,specialty_codes,domain_scope,domain_codes,version) values(?,?,?,ARRAY['ASSET_CLASS']::varchar(40)[],'ALL','SPECIFIED',ARRAY['S-A']::varchar(32)[],'SPECIFIED',ARRAY['D-A']::varchar(32)[],0)",
                UUID.randomUUID(),
                role,
                write ? "WRITE" : "READ");
        return new Fixture(
                classification("D-A"),
                classification("D-B"),
                role,
                login(user.authorUsername(), user.authorPassword()));
    }

    UUID classification(String domain) {
        ClassificationCatalogFixtures.enable(authzJdbc, domain, "S-A");
        UUID parent = null;
        String path = "/";
        for (int level = 1; level <= 3; level++) {
            UUID id = UUID.randomUUID();
            path += id + "/";
            authzJdbc.update(
                    "insert into asset.equip_class(id,parent_id,path,level,code,name,domain_code,specialty_code) values(?,?,?,?,?,'维护测试分类',?,'S-A')",
                    id,
                    parent,
                    path,
                    level,
                    id.toString(),
                    domain);
            parent = id;
        }
        return parent;
    }

    @Test
    void rejectsPartCreationOnNonLeafClassificationWithoutAudit() throws Exception {
        var f = fixture(true);
        UUID root =
                authzJdbc.queryForObject(
                        "select parent_id from asset.equip_class where id=(select parent_id from asset.equip_class where id=?)",
                        UUID.class,
                        f.own());
        long before =
                authzJdbc.queryForObject(
                        "select count(*) from sys.aud_log where action='asset.class-part.create'",
                        Long.class);
        mockMvc.perform(
                        post(url(root))
                                .session(f.session())
                                .with(csrf())
                                .contentType("application/json")
                                .content("{\"code\":\"P\",\"name\":\"非法部位\",\"sort\":0}"))
                .andExpect(status().isUnprocessableEntity());
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from asset.class_part where class_id=?",
                                Integer.class,
                                root))
                .isZero();
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.aud_log where action='asset.class-part.create'",
                                Long.class))
                .isEqualTo(before);
    }

    String url(UUID classId) {
        return "/api/v1/asset/classes/" + classId + "/parts";
    }

    UUID create(Fixture f, String code) throws Exception {
        String body =
                mockMvc.perform(
                                post(url(f.own()))
                                        .session(f.session())
                                        .with(csrf())
                                        .contentType("application/json")
                                        .content(
                                                objectMapper.writeValueAsString(
                                                        Map.of(
                                                                "code", code, "name", "轴承", "sort",
                                                                10))))
                        .andExpect(status().isCreated())
                        .andExpect(header().exists("Location"))
                        .andExpect(jsonPath("$.part.version").value(0))
                        .andExpect(jsonPath("$.part.enabled").value(true))
                        .andExpect(
                                jsonPath("$.availableActions[?(@.code == 'disable')]").isNotEmpty())
                        .andReturn()
                        .getResponse()
                        .getContentAsString();
        return UUID.fromString(objectMapper.readTree(body).get("part").get("id").asText());
    }

    @Test
    @DisplayName("AC-ASSET-012 部位新增拒绝客户端所属分类及状态参数，无业务审计写入")
    void rejectsUnknownCreateFieldsWithoutWrites() throws Exception {
        var f = fixture(true);
        long audits = authzJdbc.queryForObject("select count(*) from sys.aud_log", Long.class);
        mockMvc.perform(
                        post(url(f.own()))
                                .session(f.session())
                                .with(csrf())
                                .contentType("application/json")
                                .content(
                                        "{\"code\":\"UNSUPPORTED\",\"name\":\"部位\",\"sort\":0,\"classId\":\"客户端声明\",\"enabled\":false}"))
                .andExpect(status().isBadRequest());
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from asset.class_part where class_id=?",
                                Long.class,
                                f.own()))
                .isZero();
        assertThat(authzJdbc.queryForObject("select count(*) from sys.aud_log", Long.class))
                .isEqualTo(audits);
    }

    @Test
    @DisplayName("AC-ASSET-012 部位修改拒绝编码及状态参数，原值版本审计不变")
    void rejectsUnknownUpdateFieldsWithoutWrites() throws Exception {
        var f = fixture(true);
        UUID id = create(f, "UNCHANGED");
        long audits = authzJdbc.queryForObject("select count(*) from sys.aud_log", Long.class);
        mockMvc.perform(
                        put(url(f.own()) + "/" + id)
                                .session(f.session())
                                .with(csrf())
                                .contentType("application/json")
                                .content(
                                        "{\"version\":0,\"name\":\"不应写入\",\"sort\":99,\"code\":\"CHANGED\",\"enabled\":false}"))
                .andExpect(status().isBadRequest());
        assertThat(
                        authzJdbc.queryForObject(
                                "select enabled and version=0 and code='UNCHANGED' and name='轴承' and sort=10 and class_id=? from asset.class_part where id=?",
                                Boolean.class,
                                f.own(),
                                id))
                .isTrue();
        assertThat(authzJdbc.queryForObject("select count(*) from sys.aud_log", Long.class))
                .isEqualTo(audits);
    }

    @Test
    @DisplayName("AC-ASSET-012 部位启停拒绝客户端额外参数且状态版本审计不变")
    void rejectsUnknownStatusFieldsWithoutWrites() throws Exception {
        var f = fixture(true);
        UUID id = create(f, "UNCHANGED");
        long audits = authzJdbc.queryForObject("select count(*) from sys.aud_log", Long.class);
        for (String action : new String[] {"disable", "enable"}) {
            boolean enabled = action.equals("disable");
            authzJdbc.update("update asset.class_part set enabled=? where id=?", enabled, id);
            mockMvc.perform(
                            post(url(f.own()) + "/" + id + "/actions/" + action)
                                    .session(f.session())
                                    .with(csrf())
                                    .contentType("application/json")
                                    .content(
                                            "{\"version\":0,\"reason\":\"维护\",\"classId\":\"客户端声明\",\"enabled\":true}"))
                    .andExpect(status().isBadRequest());
            assertThat(
                            authzJdbc.queryForObject(
                                    "select enabled=? and version=0 and code='UNCHANGED' and class_id=? from asset.class_part where id=?",
                                    Boolean.class,
                                    enabled,
                                    f.own(),
                                    id))
                    .isTrue();
            assertThat(authzJdbc.queryForObject("select count(*) from sys.aud_log", Long.class))
                    .isEqualTo(audits);
        }
    }

    @Test
    void createsUpdatesAndRetainsDisabledPartWithVersionAndAudit() throws Exception {
        var f = fixture(true);
        UUID id = create(f, "BEARING");
        mockMvc.perform(
                        put(url(f.own()) + "/" + id)
                                .session(f.session())
                                .with(csrf())
                                .contentType("application/json")
                                .content("{\"version\":0,\"name\":\"驱动端轴承\",\"sort\":5}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.part.version").value(1));
        mockMvc.perform(
                        post(url(f.own()) + "/" + id + "/actions/disable")
                                .session(f.session())
                                .with(csrf())
                                .contentType("application/json")
                                .content("{\"version\":1,\"reason\":\"停用保留引用\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.part.version").value(2))
                .andExpect(jsonPath("$.part.enabled").value(false))
                .andExpect(jsonPath("$.availableActions[?(@.code == 'enable')]").isNotEmpty());
        mockMvc.perform(get(url(f.own())).session(f.session()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(id.toString()))
                .andExpect(jsonPath("$[0].code").value("BEARING"));
        mockMvc.perform(
                        post(url(f.own()) + "/" + id + "/actions/enable")
                                .session(f.session())
                                .with(csrf())
                                .contentType("application/json")
                                .content("{\"version\":2,\"reason\":\"恢复选择\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.part.version").value(3));
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.aud_log where doc_id=? and module_code='asset'",
                                Integer.class,
                                id))
                .isEqualTo(4);
        assertThat(
                        authzJdbc.queryForObject(
                                "select updated_by is not null and updated_at is not null and created_by is not null from asset.class_part where id=?",
                                Boolean.class,
                                id))
                .isTrue();
    }

    @Test
    void readScopeCannotWriteAndWrongParentCannotExposePart() throws Exception {
        var f = fixture(false);
        mockMvc.perform(
                        post(url(f.own()))
                                .session(f.session())
                                .with(csrf())
                                .contentType("application/json")
                                .content("{\"code\":\"P\",\"name\":\"部位\",\"sort\":0}"))
                .andExpect(status().isNotFound());
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from asset.class_part where class_id=?",
                                Integer.class,
                                f.own()))
                .isZero();
        UUID part = UUID.randomUUID();
        authzJdbc.update(
                "insert into asset.class_part(id,class_id,code,name) values(?,?, 'P','部位')",
                part,
                f.foreign());
        mockMvc.perform(get(url(f.own()) + "/" + part).session(f.session()))
                .andExpect(status().isNotFound());
        mockMvc.perform(get(url(f.foreign()) + "/" + part).session(f.session()))
                .andExpect(status().isNotFound());
    }

    @Test
    void rejectsStaleVersionDuplicateCodeAndRepeatedStateWithoutSideEffects() throws Exception {
        var f = fixture(true);
        UUID id = create(f, "P");
        mockMvc.perform(
                        post(url(f.own()))
                                .session(f.session())
                                .with(csrf())
                                .contentType("application/json")
                                .content("{\"code\":\"P\",\"name\":\"重名\",\"sort\":0}"))
                .andExpect(status().isConflict());
        mockMvc.perform(
                        put(url(f.own()) + "/" + id)
                                .session(f.session())
                                .with(csrf())
                                .contentType("application/json")
                                .content("{\"version\":9,\"name\":\"覆盖\",\"sort\":0}"))
                .andExpect(status().isConflict());
        mockMvc.perform(
                        post(url(f.own()) + "/" + id + "/actions/enable")
                                .session(f.session())
                                .with(csrf())
                                .contentType("application/json")
                                .content("{\"version\":0,\"reason\":\"重复\"}"))
                .andExpect(status().isConflict());
        assertThat(
                        authzJdbc.queryForObject(
                                "select version from asset.class_part where id=?",
                                Integer.class,
                                id))
                .isZero();
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.aud_log where doc_id=?",
                                Integer.class,
                                id))
                .isEqualTo(1);
    }

    @Test
    void validatesRequestsAndRevokedEditPermissionOnSameSession() throws Exception {
        var f = fixture(true);
        UUID id = create(f, "P");
        mockMvc.perform(
                        put(url(f.own()) + "/" + id)
                                .session(f.session())
                                .with(csrf())
                                .contentType("application/json")
                                .content("{\"name\":\"部位\",\"sort\":0}"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(
                        post(url(f.own()) + "/" + id + "/actions/disable")
                                .session(f.session())
                                .with(csrf())
                                .contentType("application/json")
                                .content("{\"version\":0,\"reason\":\" \"}"))
                .andExpect(status().isBadRequest());
        authzJdbc.update(
                "delete from sys.auth_role_permission where role_id=? and permission_code='asset:class:edit'",
                f.role());
        mockMvc.perform(get(url(f.own()) + "/" + id).session(f.session()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.availableActions").isEmpty());
        mockMvc.perform(
                        post(url(f.own()) + "/" + id + "/actions/disable")
                                .session(f.session())
                                .with(csrf())
                                .contentType("application/json")
                                .content("{\"version\":0,\"reason\":\"停用\"}"))
                .andExpect(status().isForbidden());
        assertThat(
                        authzJdbc.queryForObject(
                                "select version from asset.class_part where id=?",
                                Integer.class,
                                id))
                .isZero();
    }

    @Test
    void disabledParentBlocksCreationAndEnableButAllowsRetentionEdit() throws Exception {
        var f = fixture(true);
        UUID id = create(f, "P");
        authzJdbc.update("update asset.equip_class set enabled=false where id=?", f.own());
        mockMvc.perform(
                        post(url(f.own()))
                                .session(f.session())
                                .with(csrf())
                                .contentType("application/json")
                                .content("{\"code\":\"NEW\",\"name\":\"部位\",\"sort\":0}"))
                .andExpect(status().isConflict());
        mockMvc.perform(
                        post(url(f.own()) + "/" + id + "/actions/disable")
                                .session(f.session())
                                .with(csrf())
                                .contentType("application/json")
                                .content("{\"version\":0,\"reason\":\"保留历史\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.availableActions[?(@.code == 'enable')]").isEmpty());
        mockMvc.perform(
                        put(url(f.own()) + "/" + id)
                                .session(f.session())
                                .with(csrf())
                                .contentType("application/json")
                                .content("{\"version\":1,\"name\":\"历史部位\",\"sort\":2}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.part.enabled").value(false));
        mockMvc.perform(
                        post(url(f.own()) + "/" + id + "/actions/enable")
                                .session(f.session())
                                .with(csrf())
                                .contentType("application/json")
                                .content("{\"version\":2,\"reason\":\"恢复\"}"))
                .andExpect(status().isConflict());
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from asset.class_part where class_id=?",
                                Integer.class,
                                f.own()))
                .isEqualTo(1);
    }
}
