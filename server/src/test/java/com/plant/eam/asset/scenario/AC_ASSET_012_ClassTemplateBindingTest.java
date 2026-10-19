package com.plant.eam.asset.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.plant.eam.asset.support.ClassificationCatalogFixtures;
import com.plant.eam.authz.support.AuthzScenarioSupport;
import com.plant.eam.support.DemoIntegrationTest;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.transaction.annotation.Transactional;

@DemoIntegrationTest
@Transactional
@DisplayName("AC-ASSET-012 子类独立模板复制，真实IAM/authz与嵌入PG")
class AC_ASSET_012_ClassTemplateBindingTest extends AuthzScenarioSupport {
    record Fixture(
            UUID classId,
            UUID root,
            UUID source,
            UUID sourceVersion,
            UUID role,
            MockHttpSession session) {}

    Fixture fixture() throws Exception {
        ClassificationCatalogFixtures.enable(authzJdbc, "D", "S");
        var user = createDemoUsers();
        UUID role = authorRoleId(user);
        for (String permission :
                new String[] {
                    "asset:class:view",
                    "asset:class:edit",
                    "sys:attr:view",
                    "sys:attr:edit",
                    "sys:attr:publish"
                })
            authzJdbc.update(
                    "insert into sys.auth_role_permission(role_id,permission_code) values(?,?)",
                    role,
                    permission);
        authzJdbc.update(
                "insert into sys.auth_scope_rule(id,role_id,access,doc_types,org_scope,specialty_scope,specialty_codes,domain_scope,domain_codes,version) values(?,?,'WRITE',ARRAY['ASSET_CLASS']::varchar(40)[],'ALL','SPECIFIED',ARRAY['S']::varchar(32)[],'SPECIFIED',ARRAY['D']::varchar(32)[],0)",
                UUID.randomUUID(),
                role);
        UUID root = UUID.randomUUID(), middle = UUID.randomUUID(), leaf = UUID.randomUUID();
        authzJdbc.update(
                "insert into asset.equip_class(id,parent_id,path,level,code,name,domain_code,specialty_code) values(?,null,?,1,?,'专业','D','S'),(?,?,?,2,?,'大类','D','S'),(?,?,?,3,?,'子类','D','S')",
                root,
                "/" + root + "/",
                root.toString(),
                middle,
                root,
                "/" + root + "/" + middle + "/",
                middle.toString(),
                leaf,
                middle,
                "/" + root + "/" + middle + "/" + leaf + "/",
                leaf.toString());
        var session = login(user.authorUsername(), user.authorPassword());
        String source =
                mockMvc.perform(
                                post("/api/v1/attr/templates")
                                        .session(session)
                                        .with(csrf())
                                        .contentType("application/json")
                                        .content(
                                                "{\"code\":\"SOURCE_"
                                                        + UUID.randomUUID()
                                                                .toString()
                                                                .replace("-", "")
                                                        + "\",\"name\":\"源设备模板\",\"targetKind\":\"EQUIP_CLASS\",\"definition\":{\"fields\":[{\"code\":\"series\",\"name\":\"系列\",\"type\":\"TEXT\",\"required\":false,\"listable\":true,\"searchable\":true,\"importable\":true}]}}"))
                        .andExpect(status().isCreated())
                        .andReturn()
                        .getResponse()
                        .getContentAsString();
        var node = objectMapper.readTree(source);
        UUID template = UUID.fromString(node.get("id").asText());
        UUID version = UUID.fromString(node.get("versions").get(0).get("id").asText());
        mockMvc.perform(
                        post("/api/v1/attr/versions/{id}/actions/publish", version)
                                .session(session)
                                .with(csrf())
                                .contentType("application/json")
                                .content("{\"version\":0}"))
                .andExpect(status().isOk());
        return new Fixture(leaf, root, template, version, role, session);
    }

    String body(Fixture f, int version, long sourceVersion) {
        return "{\"version\":"
                + version
                + ",\"sourceTemplateId\":\""
                + f.source()
                + "\",\"sourceVersion\":"
                + sourceVersion
                + ",\"reason\":\"独立子类模板\"}";
    }

    String path(UUID classId) {
        return "/api/v1/asset/classes/" + classId + "/actions/bind-template";
    }

    UUID sourceClass(Fixture f, String domain) {
        UUID id = null, parent = null;
        String path = "/";
        for (int level = 1; level <= 3; level++) {
            id = UUID.randomUUID();
            path += id + "/";
            authzJdbc.update(
                    "insert into asset.equip_class(id,parent_id,path,level,code,name,domain_code,specialty_code) values(?,?,?,?,?,'源绑定分类',?,'S')",
                    id,
                    parent,
                    path,
                    level,
                    id.toString(),
                    domain);
            parent = id;
        }
        authzJdbc.update(
                "update sys.attr_template set target_ref=?,version=version+1 where id=?",
                id.toString(),
                f.source());
        return id;
    }

    @Test
    @DisplayName("AC-ASSET-012 复制绑定拒绝客户端范围参数且分类模板索引审计不变")
    void rejectsUnknownBindingFieldsWithoutWrites() throws Exception {
        var f = fixture();
        long fields =
                authzJdbc.queryForObject("select count(*) from sys.attr_field_index", Long.class);
        long audits = authzJdbc.queryForObject("select count(*) from sys.aud_log", Long.class);
        long templates =
                authzJdbc.queryForObject("select count(*) from sys.attr_template", Long.class);
        long versions =
                authzJdbc.queryForObject(
                        "select count(*) from sys.attr_template_version", Long.class);
        mockMvc.perform(
                        post(path(f.classId()))
                                .session(f.session())
                                .with(csrf())
                                .contentType("application/json")
                                .content(body(f, 0, 1).replace("}", ",\"scope\":\"ALL\"}")))
                .andExpect(status().isBadRequest());
        assertThat(
                        authzJdbc.queryForObject(
                                "select version from asset.equip_class where id=?",
                                Integer.class,
                                f.classId()))
                .isZero();
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.attr_template where target_ref=?",
                                Long.class,
                                f.classId().toString()))
                .isZero();
        assertThat(authzJdbc.queryForObject("select count(*) from sys.attr_template", Long.class))
                .isEqualTo(templates);
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.attr_template_version", Long.class))
                .isEqualTo(versions);
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.attr_field_index", Long.class))
                .isEqualTo(fields);
        assertThat(authzJdbc.queryForObject("select count(*) from sys.aud_log", Long.class))
                .isEqualTo(audits);
    }

    @Test
    void copiesFromReadableOtherClassWithoutMovingItsBinding() throws Exception {
        var f = fixture();
        UUID original = sourceClass(f, "D");
        mockMvc.perform(
                        post(path(f.classId()))
                                .session(f.session())
                                .with(csrf())
                                .contentType("application/json")
                                .content(body(f, 0, 2)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.template.targetRef").value(f.classId().toString()));
        assertThat(
                        authzJdbc.queryForObject(
                                "select target_ref=? and version=2 and current_version_id=? from sys.attr_template where id=?",
                                Boolean.class,
                                original.toString(),
                                f.sourceVersion(),
                                f.source()))
                .isTrue();
        assertThat(
                        authzJdbc.queryForObject(
                                "select version from asset.equip_class where id=?",
                                Integer.class,
                                original))
                .isZero();
    }

    @Test
    void refusesCopyingSourceFromForeignClassWithoutSideEffects() throws Exception {
        var f = fixture();
        sourceClass(f, "FOREIGN");
        mockMvc.perform(
                        post(path(f.classId()))
                                .session(f.session())
                                .with(csrf())
                                .contentType("application/json")
                                .content(body(f, 0, 2)))
                .andExpect(status().isNotFound());
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.attr_template where target_ref=?",
                                Integer.class,
                                f.classId().toString()))
                .isZero();
        assertThat(
                        authzJdbc.queryForObject(
                                "select version from asset.equip_class where id=?",
                                Integer.class,
                                f.classId()))
                .isZero();
    }

    @Test
    void copiesPublishedGenericTemplateAndPreservesSourceAndIndexes() throws Exception {
        var f = fixture();
        mockMvc.perform(get("/api/v1/asset/classes/{id}", f.classId()).session(f.session()))
                .andExpect(status().isOk())
                .andExpect(
                        jsonPath("$.availableActions[?(@.code == 'bind-template')]").isNotEmpty());
        String response =
                mockMvc.perform(
                                post(path(f.classId()))
                                        .session(f.session())
                                        .with(csrf())
                                        .contentType("application/json")
                                        .content(body(f, 0, 1)))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.classification.version").value(1))
                        .andExpect(
                                jsonPath(
                                                "$.classification.availableActions[?(@.code == 'bind-template')]")
                                        .isEmpty())
                        .andExpect(
                                jsonPath("$.classification.availableActions[?(@.code == 'edit')]")
                                        .isNotEmpty())
                        .andExpect(jsonPath("$.template.targetRef").value(f.classId().toString()))
                        .andExpect(jsonPath("$.template.versionNo").value(1))
                        .andExpect(jsonPath("$.template.definition.fields[0].code").value("series"))
                        .andReturn()
                        .getResponse()
                        .getContentAsString();
        var copied = objectMapper.readTree(response).get("template");
        assertThat(copied.get("templateId").asText()).isNotEqualTo(f.source().toString());
        UUID version = UUID.fromString(copied.get("versionId").asText());
        assertThat(version).isNotEqualTo(f.sourceVersion());
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.attr_field_index where template_version_id=? and field_path='series'",
                                Integer.class,
                                version))
                .isEqualTo(1);
        assertThat(
                        authzJdbc.queryForObject(
                                "select target_ref is null and version=1 and current_version_id=? from sys.attr_template where id=?",
                                Boolean.class,
                                f.sourceVersion(),
                                f.source()))
                .isTrue();
        assertThat(
                        authzJdbc.queryForObject(
                                "select status from sys.attr_template_version where id=?",
                                String.class,
                                f.sourceVersion()))
                .isEqualTo("PUBLISHED");
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.aud_log where doc_id=? and action='asset.class.bind-template'",
                                Integer.class,
                                f.classId()))
                .isEqualTo(1);
        mockMvc.perform(
                        post(path(f.classId()))
                                .session(f.session())
                                .with(csrf())
                                .contentType("application/json")
                                .content(body(f, 1, 1)))
                .andExpect(status().isConflict());
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.attr_template where target_ref=?",
                                Integer.class,
                                f.classId().toString()))
                .isEqualTo(1);
    }

    @Test
    void rejectsNonLeafStaleSourceAndClassWithoutWriting() throws Exception {
        var f = fixture();
        mockMvc.perform(
                        post(path(f.root()))
                                .session(f.session())
                                .with(csrf())
                                .contentType("application/json")
                                .content(body(f, 0, 1)))
                .andExpect(status().isUnprocessableEntity());
        mockMvc.perform(
                        post(path(f.classId()))
                                .session(f.session())
                                .with(csrf())
                                .contentType("application/json")
                                .content(body(f, 0, 9)))
                .andExpect(status().isConflict());
        mockMvc.perform(
                        post(path(f.classId()))
                                .session(f.session())
                                .with(csrf())
                                .contentType("application/json")
                                .content(body(f, 9, 1)))
                .andExpect(status().isConflict());
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.attr_template where target_ref=?",
                                Integer.class,
                                f.classId().toString()))
                .isZero();
        assertThat(
                        authzJdbc.queryForObject(
                                "select version from asset.equip_class where id=?",
                                Integer.class,
                                f.classId()))
                .isZero();
    }

    @Test
    void disabledAncestorRejectsBindingWithoutTemplatesIndexesOrAudit() throws Exception {
        var f = fixture();
        long templates =
                authzJdbc.queryForObject("select count(*) from sys.attr_template", Long.class);
        long indexes =
                authzJdbc.queryForObject("select count(*) from sys.attr_field_index", Long.class);
        authzJdbc.update("update asset.equip_class set enabled=false where id=?", f.root());
        mockMvc.perform(get("/api/v1/asset/classes/{id}", f.classId()).session(f.session()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.availableActions[?(@.code == 'bind-template')]").isEmpty());
        mockMvc.perform(
                        post(path(f.classId()))
                                .session(f.session())
                                .with(csrf())
                                .contentType("application/json")
                                .content(body(f, 0, 1)))
                .andExpect(status().isConflict());
        assertThat(authzJdbc.queryForObject("select count(*) from sys.attr_template", Long.class))
                .isEqualTo(templates);
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.attr_field_index", Long.class))
                .isEqualTo(indexes);
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.aud_log where action='asset.class.bind-template' and doc_id=?",
                                Long.class,
                                f.classId()))
                .isZero();
        assertThat(
                        authzJdbc.queryForObject(
                                "select version from asset.equip_class where id=?",
                                Integer.class,
                                f.classId()))
                .isZero();
    }

    @Test
    void deniesMissingTemplatePermissionOnExistingSession() throws Exception {
        var f = fixture();
        authzJdbc.update(
                "delete from sys.auth_role_permission where role_id=? and permission_code='sys:attr:view'",
                f.role());
        mockMvc.perform(get("/api/v1/asset/classes/{id}", f.classId()).session(f.session()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.availableActions[?(@.code == 'bind-template')]").isEmpty())
                .andExpect(jsonPath("$.availableActions[?(@.code == 'edit')]").isNotEmpty());
        mockMvc.perform(
                        post(path(f.classId()))
                                .session(f.session())
                                .with(csrf())
                                .contentType("application/json")
                                .content(body(f, 0, 1)))
                .andExpect(status().isForbidden());
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.attr_template where target_ref=?",
                                Integer.class,
                                f.classId().toString()))
                .isZero();
    }
}
