package com.plant.eam.asset.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.plant.eam.authz.support.AuthzScenarioSupport;
import com.plant.eam.support.DemoIntegrationTest;
import java.util.UUID;
import org.junit.jupiter.api.*;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.transaction.annotation.Transactional;

@DemoIntegrationTest
@Transactional
@DisplayName("AC-ASSET-012 共享制造商维护与历史保留，真实IAM及嵌入PG")
class AC_ASSET_012_ManufacturerMaintenanceTest extends AuthzScenarioSupport {
    record Fixture(UUID role, MockHttpSession session) {}

    Fixture fixture() throws Exception {
        var u = createDemoUsers();
        UUID role = authorRoleId(u);
        authzJdbc.update(
                "insert into sys.auth_role_permission(role_id,permission_code) values(?,'asset:model:edit')",
                role);
        return new Fixture(role, login(u.authorUsername(), u.authorPassword()));
    }

    String url(UUID id) {
        return "/api/v1/asset/manufacturers" + (id == null ? "" : "/" + id);
    }

    String body(String name) {
        return "{\"name\":\""
                + name
                + "\",\"shortName\":\"公开简称\",\"country\":\"公开国家\",\"contact\":\"企业公开联系方式\",\"remark\":\"维护备注\"}";
    }

    UUID create(Fixture f, String name) throws Exception {
        var json =
                mockMvc.perform(
                                post(url(null))
                                        .session(f.session())
                                        .with(csrf())
                                        .contentType("application/json")
                                        .content(body(name)))
                        .andExpect(status().isCreated())
                        .andExpect(header().exists("Location"))
                        .andExpect(jsonPath("$.version").value(0))
                        .andExpect(
                                jsonPath("$.availableActions[?(@.code == 'disable')]").isNotEmpty())
                        .andReturn()
                        .getResponse()
                        .getContentAsString();
        return UUID.fromString(objectMapper.readTree(json).get("id").asText());
    }

    void action(Fixture f, UUID id, String action, int version, int status) throws Exception {
        mockMvc.perform(
                        post(url(id) + "/actions/" + action)
                                .session(f.session())
                                .with(csrf())
                                .contentType("application/json")
                                .content("{\"version\":" + version + ",\"reason\":\"目录维护\"}"))
                .andExpect(status().is(status));
    }

    @Test
    void createsEditsAndAuditsPublicDirectoryWithoutClassScope() throws Exception {
        var f = fixture();
        UUID id = create(f, "公开制造商");
        mockMvc.perform(
                        put(url(id))
                                .session(f.session())
                                .with(csrf())
                                .contentType("application/json")
                                .content(body("修改名称").replace("}", ",\"version\":0}")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("修改名称"))
                .andExpect(jsonPath("$.version").value(1));
        mockMvc.perform(get(url(null)).session(f.session()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.page").value(1))
                .andExpect(jsonPath("$.items[0].id").value(id.toString()));
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.aud_log where doc_id=? and action in ('asset.manufacturer.create','asset.manufacturer.update')",
                                Long.class,
                                id))
                .isEqualTo(2);
    }

    @Test
    void disabledManufacturerPreservesModelAndUniqueNameAndCanEnable() throws Exception {
        var f = fixture();
        UUID id = create(f, "历史厂家"), root = UUID.randomUUID(), model = UUID.randomUUID();
        authzJdbc.update(
                "insert into asset.equip_class(id,path,level,code,name,domain_code,specialty_code) values(?,?,1,?,'历史专业','D','S')",
                root,
                "/" + root + "/",
                root.toString());
        authzJdbc.update(
                "insert into asset.model(id,manufacturer_id,model_no,class_id) values(?,?,'历史型号',?)",
                model,
                id,
                root);
        var before = authzJdbc.queryForMap("select * from asset.model where id=?", model);
        action(f, id, "disable", 0, 200);
        assertThat(authzJdbc.queryForMap("select * from asset.model where id=?", model))
                .isEqualTo(before);
        mockMvc.perform(
                        post(url(null))
                                .session(f.session())
                                .with(csrf())
                                .contentType("application/json")
                                .content(body("历史厂家")))
                .andExpect(status().isConflict());
        mockMvc.perform(get(url(id)).session(f.session()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(false))
                .andExpect(jsonPath("$.availableActions[?(@.code == 'enable')]").isNotEmpty());
        action(f, id, "enable", 1, 200);
        action(f, id, "enable", 2, 409);
        action(f, id, "disable", 1, 409);
        assertThat(authzJdbc.queryForMap("select * from asset.model where id=?", model))
                .isEqualTo(before);
    }

    @Test
    void invalidAndDuplicateRenameDoNotMutateOrAudit() throws Exception {
        var f = fixture();
        UUID id = create(f, "厂家一");
        create(f, "厂家二");
        mockMvc.perform(
                        put(url(id))
                                .session(f.session())
                                .with(csrf())
                                .contentType("application/json")
                                .content(body("厂家二").replace("}", ",\"version\":0}")))
                .andExpect(status().isConflict());
        for (String value :
                new String[] {
                    body("不应保存").replace("}", ",\"enabled\":false}"),
                    "{\"name\":\" \"}",
                    "{\"name\":\"名称\",\"version\":0}"
                })
            mockMvc.perform(
                            post(url(null))
                                    .session(f.session())
                                    .with(csrf())
                                    .contentType("application/json")
                                    .content(value))
                    .andExpect(status().isBadRequest());
        mockMvc.perform(get(url(null)).session(f.session()).param("size", "501"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(get(url(UUID.randomUUID())).session(f.session()))
                .andExpect(status().isNotFound());
        assertThat(
                        authzJdbc.queryForObject(
                                "select version from asset.manufacturer where id=?",
                                Integer.class,
                                id))
                .isZero();
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.aud_log where doc_id=? and action='asset.manufacturer.update'",
                                Long.class,
                                id))
                .isZero();
    }

    @Test
    void revokedPermissionDeniesSameSessionReadAndWrite() throws Exception {
        var f = fixture();
        UUID id = create(f, "权限厂家");
        authzJdbc.update(
                "delete from sys.auth_role_permission where role_id=? and permission_code='asset:model:edit'",
                f.role());
        mockMvc.perform(get(url(id)).session(f.session())).andExpect(status().isForbidden());
        mockMvc.perform(
                        post(url(null))
                                .session(f.session())
                                .with(csrf())
                                .contentType("application/json")
                                .content(body("不得新增")))
                .andExpect(status().isForbidden());
        assertThat(authzJdbc.queryForObject("select count(*) from asset.manufacturer", Long.class))
                .isEqualTo(1);
    }

    @Test
    void pageOrderAndUnknownWriteFieldsAreEnforced() throws Exception {
        var f = fixture();
        UUID second = create(f, "B公开目录"), first = create(f, "A公开目录");
        mockMvc.perform(get(url(null)).session(f.session()).param("size", "1").param("page", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(2))
                .andExpect(jsonPath("$.items[0].id").value(first.toString()));
        mockMvc.perform(get(url(null)).session(f.session()).param("size", "1").param("page", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").value(second.toString()));
        mockMvc.perform(
                        put(url(first))
                                .session(f.session())
                                .with(csrf())
                                .contentType("application/json")
                                .content("{\"version\":0,\"name\":\"不得保留\",\"enabled\":false}"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(
                        post(url(first) + "/actions/disable")
                                .session(f.session())
                                .with(csrf())
                                .contentType("application/json")
                                .content("{\"version\":0,\"reason\":\"无效字段\",\"name\":\"不得保留\"}"))
                .andExpect(status().isBadRequest());
        assertThat(
                        authzJdbc.queryForObject(
                                "select version from asset.manufacturer where id=?",
                                Integer.class,
                                first))
                .isZero();
    }
}
