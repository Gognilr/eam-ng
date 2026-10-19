package com.plant.eam.asset.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.plant.eam.authz.support.AuthzScenarioSupport;
import com.plant.eam.support.DemoIntegrationTest;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.transaction.annotation.Transactional;

@DemoIntegrationTest
@Transactional
@DisplayName("AC-ASSET-012 Q-475 目录停用阻止新引用，真实IAM/HTTP及嵌入PG；停用状态由受控SQL夹具建立")
class AC_ASSET_012_ClassificationCatalogAvailabilityTest extends AuthzScenarioSupport {
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void disabledCatalogBlocksNewReferencesAndEnableButRetainsHistoryAndMaintenance(boolean domain)
            throws Exception {
        var user = createDemoUsers();
        UUID role = authorRoleId(user);
        for (String p :
                new String[] {
                    "asset:class:view",
                    "asset:class:edit",
                    "asset:model:edit",
                    "sys:attr:view",
                    "sys:attr:edit",
                    "sys:attr:publish"
                })
            authzJdbc.update(
                    "insert into sys.auth_role_permission(role_id,permission_code) values(?,?)",
                    role,
                    p);
        authzJdbc.update(
                "insert into sys.auth_scope_rule(id,role_id,access,doc_types,org_scope,specialty_scope,domain_scope,version) values(?,?,'WRITE',ARRAY['ASSET_CLASS']::varchar(40)[],'ALL','ALL','ALL',0)",
                UUID.randomUUID(),
                role);
        String code = UUID.randomUUID().toString().replace("-", "");
        authzJdbc.update(
                "insert into asset.asset_domain(id,code,name) values(?,?,'目录验收域')",
                UUID.randomUUID(),
                code);
        authzJdbc.update(
                "insert into sys.cfg_dict_item(type_code,code,name) values('SPECIALTY',?,'目录验收专业')",
                code);
        UUID root = UUID.randomUUID(),
                middle = UUID.randomUUID(),
                leaf = UUID.randomUUID(),
                part = UUID.randomUUID(),
                manufacturer = UUID.randomUUID(),
                model = UUID.randomUUID();
        UUID parent = null;
        String path = "/";
        int level = 0;
        for (UUID id : new UUID[] {root, middle, leaf}) {
            path += id + "/";
            authzJdbc.update(
                    "insert into asset.equip_class(id,parent_id,path,level,code,name,domain_code,specialty_code) values(?,?,?,?,?,'目录分类',?,?)",
                    id,
                    parent,
                    path,
                    ++level,
                    id.toString(),
                    code,
                    code);
            parent = id;
        }
        authzJdbc.update(
                "insert into asset.class_part(id,class_id,code,name,enabled) values(?,?,'OLD','历史部位',false)",
                part,
                leaf);
        authzJdbc.update(
                "insert into asset.manufacturer(id,name) values(? ,?)",
                manufacturer,
                manufacturer.toString());
        authzJdbc.update(
                "insert into asset.model(id,manufacturer_id,model_no,class_id,common_attrs) values(?,?,'OLD',?,'{}')",
                model,
                manufacturer,
                leaf);
        MockHttpSession session = login(user.authorUsername(), user.authorPassword());
        String templateText =
                mockMvc.perform(
                                post("/api/v1/attr/templates")
                                        .session(session)
                                        .with(csrf())
                                        .contentType("application/json")
                                        .content(
                                                "{\"code\":\"C_"
                                                        + code
                                                        + "\",\"name\":\"源模板\",\"targetKind\":\"EQUIP_CLASS\",\"definition\":{\"fields\":[{\"code\":\"x\",\"name\":\"参数\",\"type\":\"TEXT\",\"required\":false}]}}"))
                        .andExpect(status().isCreated())
                        .andReturn()
                        .getResponse()
                        .getContentAsString();
        var template = objectMapper.readTree(templateText);
        String versionId = template.path("versions").get(0).path("id").asText();
        mockMvc.perform(
                        post("/api/v1/attr/versions/{id}/actions/publish", versionId)
                                .session(session)
                                .with(csrf())
                                .contentType("application/json")
                                .content("{\"version\":0}"))
                .andExpect(status().isOk());
        if (domain)
            authzJdbc.update("update asset.asset_domain set enabled=false where code=?", code);
        else
            authzJdbc.update(
                    "update sys.cfg_dict_item set enabled=false where type_code='SPECIALTY' and code=?",
                    code);
        long audits = authzJdbc.queryForObject("select count(*) from sys.aud_log", Long.class);
        String base = "/api/v1/asset/classes/" + leaf;
        mockMvc.perform(get(base).session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.availableActions[?(@.code == 'bind-template')]").isEmpty());
        mockMvc.perform(get(base + "/parts/" + part).session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.availableActions[?(@.code == 'enable')]").isEmpty());
        mockMvc.perform(
                        post(base + "/parts")
                                .session(session)
                                .with(csrf())
                                .contentType("application/json")
                                .content("{\"code\":\"NEW\",\"name\":\"新部位\",\"sort\":0}"))
                .andExpect(status().isUnprocessableEntity());
        mockMvc.perform(
                        post("/api/v1/asset/models")
                                .session(session)
                                .with(csrf())
                                .contentType("application/json")
                                .content(
                                        "{\"manufacturerId\":\""
                                                + manufacturer
                                                + "\",\"classId\":\""
                                                + leaf
                                                + "\",\"modelNo\":\"NEW\"}"))
                .andExpect(status().isUnprocessableEntity());
        mockMvc.perform(
                        post(base + "/parts/" + part + "/actions/enable")
                                .session(session)
                                .with(csrf())
                                .contentType("application/json")
                                .content("{\"version\":0,\"reason\":\"启用\"}"))
                .andExpect(status().isUnprocessableEntity());
        mockMvc.perform(
                        post(base + "/actions/bind-template")
                                .session(session)
                                .with(csrf())
                                .contentType("application/json")
                                .content(
                                        "{\"version\":0,\"sourceTemplateId\":\""
                                                + template.path("id").asText()
                                                + "\",\"sourceVersion\":1,\"reason\":\"绑定\"}"))
                .andExpect(status().isUnprocessableEntity());
        authzJdbc.update("update asset.equip_class set enabled=false where id=?", root);
        mockMvc.perform(
                        post("/api/v1/asset/classes/" + root + "/actions/enable")
                                .session(session)
                                .with(csrf())
                                .contentType("application/json")
                                .content("{\"version\":0,\"reason\":\"启用\"}"))
                .andExpect(status().isUnprocessableEntity());
        assertThat(authzJdbc.queryForObject("select count(*) from sys.aud_log", Long.class))
                .isEqualTo(audits);
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from asset.class_part where class_id=?",
                                Long.class,
                                leaf))
                .isEqualTo(1);
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from asset.model where class_id=?",
                                Long.class,
                                leaf))
                .isEqualTo(1);
        assertThat(
                        authzJdbc.queryForObject(
                                "select enabled from asset.equip_class where id=?",
                                Boolean.class,
                                leaf))
                .isTrue();
        assertThat(
                        authzJdbc.queryForObject(
                                "select enabled from asset.model where id=?", Boolean.class, model))
                .isTrue();
        mockMvc.perform(get("/api/v1/asset/models/" + model).session(session))
                .andExpect(status().isOk());
        mockMvc.perform(get(base + "/parts/" + part).session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.availableActions[?(@.code == 'enable')]").isEmpty());
        mockMvc.perform(get("/api/v1/asset/classes/" + root).session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.availableActions[?(@.code == 'enable')]").isEmpty());
        mockMvc.perform(
                        put(base)
                                .session(session)
                                .with(csrf())
                                .contentType("application/json")
                                .content("{\"version\":0,\"name\":\"保留维护\",\"sort\":2}"))
                .andExpect(status().isOk());
        mockMvc.perform(
                        put(base + "/parts/" + part)
                                .session(session)
                                .with(csrf())
                                .contentType("application/json")
                                .content("{\"version\":0,\"name\":\"保留部位维护\",\"sort\":2}"))
                .andExpect(status().isOk());
    }
}
