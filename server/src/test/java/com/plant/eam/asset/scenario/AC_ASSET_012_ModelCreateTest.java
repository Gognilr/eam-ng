package com.plant.eam.asset.scenario;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.plant.eam.asset.support.ClassificationCatalogFixtures;
import com.plant.eam.attr.api.*;
import com.plant.eam.audit.api.*;
import com.plant.eam.authz.support.AuthzScenarioSupport;
import com.plant.eam.common.security.UserPrincipal;
import com.plant.eam.support.DemoIntegrationTest;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import tools.jackson.databind.node.ObjectNode;

@DemoIntegrationTest
@DisplayName("AC-ASSET-012 型号创建、引用状态和审计原子事务，真实IAM/嵌入PG；非完整CRUD")
class AC_ASSET_012_ModelCreateTest extends AuthzScenarioSupport {
    private static final java.util.concurrent.atomic.AtomicInteger EQUIPMENT_FIXTURE_SEQUENCE =
            new java.util.concurrent.atomic.AtomicInteger();

    @org.springframework.beans.factory.annotation.Autowired
    com.plant.eam.authz.app.RoleManagementService roleManagement;

    @org.springframework.beans.factory.annotation.Autowired com.plant.eam.file.api.FileApi files;

    @MockitoSpyBean(name = "auditHashService")
    AuditApi audit;

    @MockitoSpyBean(name = "classTemplateDefaultsService")
    ClassTemplateDefaultsApi parameterValidation;

    @MockitoSpyBean(name = "modelFileDefaultsValidator")
    com.plant.eam.attr.spi.AttrDefaultReferenceValidator fileValidation;

    record Fixture(
            UUID root,
            UUID leaf,
            UUID manufacturer,
            UUID actor,
            UUID role,
            MockHttpSession session) {}

    UUID classification(String domain, String specialty) {
        ClassificationCatalogFixtures.enable(authzJdbc, domain, specialty);
        UUID root = UUID.randomUUID(), mid = UUID.randomUUID(), leaf = UUID.randomUUID();
        authzJdbc.update(
                "insert into asset.equip_class(id,parent_id,path,level,code,name,domain_code,specialty_code) values(?,null,?,1,?,'专业',?,?),(?,?,?,2,?,'大类',?,?),(?,?,?,3,?,'子类',?,?)",
                root,
                "/" + root + "/",
                root.toString(),
                domain,
                specialty,
                mid,
                root,
                "/" + root + "/" + mid + "/",
                mid.toString(),
                domain,
                specialty,
                leaf,
                mid,
                "/" + root + "/" + mid + "/" + leaf + "/",
                leaf.toString(),
                domain,
                specialty);
        return leaf;
    }

    Fixture fixture(String access) throws Exception {
        return fixture(access, new String[0]);
    }

    Fixture fixture(String access, String... additionalPermissions) throws Exception {
        var user = createDemoUsers();
        UUID role = authorRoleId(user);
        for (String p :
                new String[] {
                    "asset:class:view",
                    "asset:model:edit",
                    "sys:attr:view",
                    "sys:attr:edit",
                    "sys:attr:publish"
                })
            authzJdbc.update(
                    "insert into sys.auth_role_permission(role_id,permission_code) values(?,?)",
                    role,
                    p);
        for (String p : additionalPermissions)
            authzJdbc.update(
                    "insert into sys.auth_role_permission(role_id,permission_code) values(?,?)",
                    role,
                    p);
        authzJdbc.update(
                "insert into sys.auth_scope_rule(id,role_id,access,doc_types,org_scope,specialty_scope,specialty_codes,domain_scope,domain_codes,version) values(?,?,?,ARRAY['ASSET_CLASS']::varchar(40)[],'ALL','SPECIFIED',ARRAY['S-A']::varchar(32)[],'SPECIFIED',ARRAY['D-A']::varchar(32)[],0)",
                UUID.randomUUID(),
                role,
                access);
        UUID leaf = classification("D-A", "S-A");
        UUID root =
                authzJdbc.queryForObject(
                        "select p.parent_id from asset.equip_class c join asset.equip_class p on p.id=c.parent_id where c.id=?",
                        UUID.class,
                        leaf);
        UUID manufacturer = UUID.randomUUID();
        authzJdbc.update(
                "insert into asset.manufacturer(id,name) values(?,?)",
                manufacturer,
                "创建厂家" + manufacturer);
        var session = login(user.authorUsername(), user.authorPassword());
        UUID actor =
                ((UserPrincipal)
                                ((SecurityContext) session.getAttribute("SPRING_SECURITY_CONTEXT"))
                                        .getAuthentication()
                                        .getPrincipal())
                        .userId();
        return new Fixture(root, leaf, manufacturer, actor, role, session);
    }

    ObjectNode request(Fixture f) {
        var body = objectMapper.createObjectNode();
        body.put("manufacturerId", f.manufacturer().toString());
        body.put("classId", f.leaf().toString());
        body.put("modelNo", "MODEL_" + UUID.randomUUID());
        body.put("remark", "型号备注");
        return body;
    }

    org.springframework.test.web.servlet.ResultActions create(Fixture f, ObjectNode body)
            throws Exception {
        return mockMvc.perform(
                post("/api/v1/asset/models")
                        .session(f.session())
                        .with(csrf())
                        .contentType("application/json")
                        .content(objectMapper.writeValueAsString(body)));
    }

    long models(Fixture f) {
        return authzJdbc.queryForObject(
                "select count(*) from asset.model where manufacturer_id=?",
                Long.class,
                f.manufacturer());
    }

    long audits() {
        return authzJdbc.queryForObject(
                "select count(*) from sys.aud_log where action='asset.model.create'", Long.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"identity", "parameters", "ownership", "state", "actor"})
    void changedModelAfterActualAuditIsRejectedAndRollsBack(String field) throws Exception {
        var f = fixture("WRITE");
        UUID otherClass = classification("D-A", "S-A");
        long beforeModels =
                authzJdbc.queryForObject("select count(*) from asset.model", Long.class);
        long beforeAudits = audits();
        doAnswer(
                        call -> {
                            AuditCommand command = call.getArgument(0);
                            var receipt = call.callRealMethod();
                            if ("asset.model.create".equals(command.action())) {
                                switch (field) {
                                    case "identity" ->
                                            authzJdbc.update(
                                                    "update asset.model set model_no='受控改写编号' where id=?",
                                                    command.docId());
                                    case "parameters" ->
                                            authzJdbc.update(
                                                    "update asset.model set common_attrs='{\"非模板字段\":1}'::jsonb where id=?",
                                                    command.docId());
                                    case "ownership" ->
                                            authzJdbc.update(
                                                    "update asset.model set class_id=? where id=?",
                                                    otherClass,
                                                    command.docId());
                                    case "state" ->
                                            authzJdbc.update(
                                                    "update asset.model set enabled=false,version=version+1 where id=?",
                                                    command.docId());
                                    case "actor" ->
                                            authzJdbc.update(
                                                    "update asset.model set created_by=? where id=?",
                                                    UUID.randomUUID(),
                                                    command.docId());
                                    default -> throw new IllegalArgumentException("受控改写字段无效");
                                }
                            }
                            return receipt;
                        })
                .when(audit)
                .log(any());
        create(f, request(f)).andExpect(status().isForbidden());
        assertThat(authzJdbc.queryForObject("select count(*) from asset.model", Long.class))
                .isEqualTo(beforeModels);
        assertThat(audits()).isEqualTo(beforeAudits);
    }

    @Test
    void createsEmptyParametersWithActualIdentityAndAudit() throws Exception {
        var f = fixture("WRITE");
        var body = request(f);
        long before = audits();
        var response =
                create(f, body)
                        .andExpect(status().isCreated())
                        .andExpect(jsonPath("$.version").value(0))
                        .andExpect(jsonPath("$.enabled").value(true))
                        .andExpect(jsonPath("$.commonAttrs").isMap())
                        .andExpect(jsonPath("$.createdBy").value(f.actor().toString()))
                        .andExpect(jsonPath("$.availableActions[0].code").value("disable"))
                        .andReturn()
                        .getResponse();
        UUID id =
                UUID.fromString(
                        objectMapper.readTree(response.getContentAsString()).get("id").asText());
        assertThat(id.version()).isEqualTo(7);
        assertThat(response.getHeader("Location")).isEqualTo("/api/v1/asset/models/" + id);
        mockMvc.perform(get("/api/v1/asset/models/{id}", id).session(f.session()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.modelNo").value(body.get("modelNo").asString()));
        assertThat(models(f)).isEqualTo(1);
        assertThat(audits()).isEqualTo(before + 1);
        assertThat(
                        authzJdbc.queryForObject(
                                "select attr_version_id from asset.model where id=?",
                                UUID.class,
                                id))
                .isNull();
    }

    UUID template(Fixture f) throws Exception {
        authzJdbc.update(
                "insert into sys.auth_role_permission(role_id,permission_code) values(?,'asset:class:edit')",
                f.role());
        var body = objectMapper.createObjectNode();
        body.put("code", "CREATE_" + UUID.randomUUID().toString().replace("-", ""));
        body.put("name", "创建模板");
        body.put("targetKind", "EQUIP_CLASS");
        body.put("targetRef", f.leaf().toString());
        body.set(
                "definition",
                objectMapper.readTree(
                        "{\"fields\":[{\"code\":\"power\",\"name\":\"功率\",\"type\":\"NUMBER\",\"required\":true,\"min\":0,\"max\":100},{\"code\":\"series\",\"name\":\"系列\",\"type\":\"TEXT\",\"required\":true}]}"));
        ((tools.jackson.databind.node.ArrayNode) body.path("definition").path("fields"))
                .add(
                        objectMapper.readTree(
                                "{\"code\":\"location\",\"name\":\"默认位置\",\"type\":\"REF_LOCATION\"}"));
        ((tools.jackson.databind.node.ArrayNode) body.path("definition").path("fields"))
                .add(
                        objectMapper.readTree(
                                "{\"code\":\"equipment\",\"name\":\"默认设备\",\"type\":\"REF_EQUIPMENT\"}"));
        ((tools.jackson.databind.node.ArrayNode) body.path("definition").path("fields"))
                .add(
                        objectMapper.readTree(
                                "{\"code\":\"person\",\"name\":\"默认人员\",\"type\":\"REF_PERSON\"}"));
        ((tools.jackson.databind.node.ArrayNode) body.path("definition").path("fields"))
                .add(
                        objectMapper.readTree(
                                "{\"code\":\"organization\",\"name\":\"默认组织\",\"type\":\"REF_ORG\"}"));
        ((tools.jackson.databind.node.ArrayNode) body.path("definition").path("fields"))
                .add(
                        objectMapper.readTree(
                                "{\"code\":\"files\",\"name\":\"默认附件\",\"type\":\"FILE\"}"));
        String result =
                mockMvc.perform(
                                post("/api/v1/attr/templates")
                                        .session(f.session())
                                        .with(csrf())
                                        .contentType("application/json")
                                        .content(objectMapper.writeValueAsString(body)))
                        .andExpect(status().isCreated())
                        .andReturn()
                        .getResponse()
                        .getContentAsString();
        UUID version =
                UUID.fromString(
                        objectMapper.readTree(result).get("versions").get(0).get("id").asText());
        mockMvc.perform(
                        post("/api/v1/attr/versions/{id}/actions/publish", version)
                                .session(f.session())
                                .with(csrf())
                                .contentType("application/json")
                                .content("{\"version\":0}"))
                .andExpect(status().isOk());
        authzJdbc.update(
                "delete from sys.auth_role_permission where role_id=? and permission_code='asset:class:edit'",
                f.role());
        return version;
    }

    @Test
    void actualLocationDefaultCreatesAndKeepsStoppedOriginalOnUpdate() throws Exception {
        var f = fixture("WRITE");
        UUID version = template(f), location = defaultLocation(f);
        var body = request(f);
        body.put("attrVersionId", version.toString());
        body.set(
                "commonAttrs",
                objectMapper.createObjectNode().put("location", location.toString()));
        var result = create(f, body).andExpect(status().isCreated()).andReturn().getResponse();
        UUID model =
                UUID.fromString(
                        objectMapper.readTree(result.getContentAsString()).path("id").asString());
        authzJdbc.update("update asset.location set status='DISABLED' where id=?", location);
        var update =
                objectMapper
                        .createObjectNode()
                        .put("version", 0)
                        .put("attrVersionId", version.toString());
        update.set("commonAttrs", body.get("commonAttrs").deepCopy());
        update.put("remark", "停用后保留已有位置默认引用");
        mockMvc.perform(
                        put("/api/v1/asset/models/{id}", model)
                                .session(f.session())
                                .with(csrf())
                                .contentType("application/json")
                                .content(objectMapper.writeValueAsString(update)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.commonAttrs.location").value(location.toString()));
        create(f, body).andExpect(status().isConflict());
        assertThat(models(f)).isEqualTo(1);
    }

    UUID defaultLocation(Fixture f) {
        authzJdbc.update(
                "insert into sys.auth_role_permission(role_id,permission_code) values(?,'asset:location:view')",
                f.role());
        authzJdbc.update(
                "insert into sys.auth_scope_rule(id,role_id,access,doc_types,org_scope,specialty_scope,domain_scope,version) values(?,?,'READ',ARRAY['ASSET_LOCATION']::varchar(40)[],'ALL','ALL','ALL',0)",
                UUID.randomUUID(),
                f.role());
        UUID id = UUID.randomUUID();
        authzJdbc.update(
                "insert into asset.location(id,sync_seq,path,depth,node_type,code,name) values(?,1,?,1,'SITE',?,'默认位置')",
                id,
                "/" + id + "/",
                id.toString().substring(0, 20));
        return id;
    }

    UUID defaultPerson(Fixture f) {
        authzJdbc.update(
                "insert into sys.auth_role_permission(role_id,permission_code) values(?,'sys:person:view')",
                f.role());
        authzJdbc.update(
                "insert into sys.auth_scope_rule(id,role_id,access,doc_types,org_scope,specialty_scope,domain_scope,version) values(?,?,'READ',ARRAY['ORG_PERSON']::varchar(40)[],'ALL','ALL','ALL',0)",
                UUID.randomUUID(),
                f.role());
        UUID unit =
                authzJdbc.queryForObject(
                        "select p.org_unit_id from sys.org_person p join sys.iam_user u on u.person_id=p.id where u.id=?",
                        UUID.class,
                        f.actor());
        UUID id = UUID.randomUUID();
        authzJdbc.update(
                "insert into sys.org_person(id,emp_no,name,org_unit_id) values(?,?, '默认引用人员',?)",
                id,
                id.toString().substring(0, 32),
                unit);
        return id;
    }

    UUID defaultOrganization(Fixture f) {
        UUID id = UUID.randomUUID();
        authzJdbc.update(
                "insert into sys.org_unit(id,path,depth,code,name,type_code) select ?,?,1,?,?,type_code from sys.org_unit where id=?",
                id,
                "/" + id + "/",
                id.toString().substring(0, 32),
                "默认组织" + id,
                organizationId(f.actor()));
        authzJdbc.update(
                "insert into sys.auth_scope_rule(id,role_id,access,doc_types,org_scope,org_ids,specialty_scope,domain_scope,version) values(?,?,'READ',ARRAY['ORG_UNIT']::varchar(40)[],'SPECIFIED',array[?]::uuid[],'ALL','ALL',0)",
                UUID.randomUUID(),
                f.role(),
                id);
        return id;
    }

    UUID uploadedDefaultFile(Fixture f) throws Exception {
        return uploadedDefaultFile(f.session());
    }

    UUID uploadedDefaultFile(MockHttpSession session) throws Exception {
        var response =
                mockMvc.perform(
                                multipart("/api/v1/file/files")
                                        .file(
                                                new org.springframework.mock.web.MockMultipartFile(
                                                        "file",
                                                        "model-default.jpg",
                                                        null,
                                                        sampleJpeg()))
                                        .param("category", "PHOTO")
                                        .session(session)
                                        .with(csrf()))
                        .andExpect(status().isOk())
                        .andReturn()
                        .getResponse();
        return UUID.fromString(
                objectMapper.readTree(response.getContentAsString()).path("id").asString());
    }

    @Test
    void actualFileDefaultBindsToModelAndClearKeepsHistory() throws Exception {
        var f = fixture("WRITE");
        UUID version = template(f), file = uploadedDefaultFile(f);
        var body = request(f);
        body.put("attrVersionId", version.toString());
        var values = objectMapper.createObjectNode();
        values.putArray("files").add(file.toString());
        body.set("commonAttrs", values);
        var response = create(f, body).andExpect(status().isCreated()).andReturn().getResponse();
        UUID model =
                UUID.fromString(
                        objectMapper.readTree(response.getContentAsString()).path("id").asString());
        assertThat(
                        authzJdbc.queryForObject(
                                "select status from sys.file_object where id=?",
                                String.class,
                                file))
                .isEqualTo("ACTIVE");
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.file_ref where file_id=? and doc_type='ASSET_MODEL' and doc_id=? and removed=false",
                                Integer.class,
                                file,
                                model))
                .isEqualTo(1);
        mockMvc.perform(get("/api/v1/file/files/{id}/content", file).session(f.session()))
                .andExpect(status().isOk());
        var clear = objectMapper.createObjectNode().put("version", 0).putNull("commonAttrs");
        mockMvc.perform(
                        put("/api/v1/asset/models/{id}", model)
                                .session(f.session())
                                .with(csrf())
                                .contentType("application/json")
                                .content(objectMapper.writeValueAsString(clear)))
                .andExpect(status().isOk());
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.file_ref where file_id=? and removed=false",
                                Integer.class,
                                file))
                .isEqualTo(1);
        assertThat(
                        authzJdbc.queryForObject(
                                "select status from sys.file_object where id=?",
                                String.class,
                                file))
                .isEqualTo("ACTIVE");
        create(f, body).andExpect(status().isNotFound());
        assertThat(models(f)).isEqualTo(1);
        var reuse =
                objectMapper
                        .createObjectNode()
                        .put("version", 1)
                        .put("attrVersionId", version.toString());
        reuse.set("commonAttrs", values.deepCopy());
        mockMvc.perform(
                        put("/api/v1/asset/models/{id}", model)
                                .session(f.session())
                                .with(csrf())
                                .contentType("application/json")
                                .content(objectMapper.writeValueAsString(reuse)))
                .andExpect(status().isOk());
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.file_ref where file_id=?",
                                Integer.class,
                                file))
                .isEqualTo(1);
    }

    @Test
    void fileDefaultRejectsOtherUploadAndAuditFailureRollsBackBinding() throws Exception {
        var f = fixture("WRITE");
        UUID version = template(f), own = uploadedDefaultFile(f);
        var other = createDemoUsers();
        UUID foreign = uploadedDefaultFile(login(other.authorUsername(), other.authorPassword()));
        var body = request(f).put("attrVersionId", version.toString());
        var values = objectMapper.createObjectNode();
        values.putArray("files").add(foreign.toString());
        body.set("commonAttrs", values);
        create(f, body).andExpect(status().isNotFound());
        values.putArray("files").add(own.toString());
        long before = audits();
        doReturn(null).when(audit).log(any());
        create(f, body).andExpect(status().isInternalServerError());
        assertThat(models(f)).isZero();
        assertThat(audits()).isEqualTo(before);
        for (UUID file : List.of(own, foreign)) {
            assertThat(
                            authzJdbc.queryForObject(
                                    "select status from sys.file_object where id=?",
                                    String.class,
                                    file))
                    .isEqualTo("TEMP");
            assertThat(
                            authzJdbc.queryForObject(
                                    "select count(*) from sys.file_ref where file_id=?",
                                    Integer.class,
                                    file))
                    .isZero();
        }
    }

    @Test
    void fileContentAndDocumentListingFollowCurrentModelScope() throws Exception {
        var f = fixture("WRITE", "sys:role:edit");
        UUID version = template(f), file = uploadedDefaultFile(f);
        var body = request(f).put("attrVersionId", version.toString());
        var values = objectMapper.createObjectNode();
        values.putArray("files").add(file.toString());
        body.set("commonAttrs", values);
        var response = create(f, body).andExpect(status().isCreated()).andReturn().getResponse();
        UUID model =
                UUID.fromString(
                        objectMapper.readTree(response.getContentAsString()).path("id").asString());
        org.springframework.security.core.context.SecurityContextHolder.setContext(
                (SecurityContext) f.session().getAttribute("SPRING_SECURITY_CONTEXT"));
        try {
            assertThat(files.forDocument("ASSET_MODEL", model))
                    .extracting(com.plant.eam.file.api.FileInfo::id)
                    .containsExactly(file);
        } finally {
            org.springframework.security.core.context.SecurityContextHolder.clearContext();
        }
        var other = createDemoUsers();
        var otherSession = login(other.authorUsername(), other.authorPassword());
        mockMvc.perform(get("/api/v1/file/files/{id}/content", file).session(otherSession))
                .andExpect(status().isNotFound());
        UUID rule =
                authzJdbc.queryForObject(
                        "select id from sys.auth_scope_rule where role_id=? and 'ASSET_CLASS'=any(doc_types)",
                        UUID.class,
                        f.role());
        mockMvc.perform(
                        delete("/api/v1/authz/roles/{id}/scope-rules/{ruleId}", f.role(), rule)
                                .param("version", "0")
                                .session(f.session())
                                .with(csrf()))
                .andExpect(status().isNoContent());
        mockMvc.perform(get("/api/v1/file/files/{id}/content", file).session(f.session()))
                .andExpect(status().isNotFound());
        org.springframework.security.core.context.SecurityContextHolder.setContext(
                (SecurityContext) f.session().getAttribute("SPRING_SECURITY_CONTEXT"));
        try {
            assertThatThrownBy(() -> files.forDocument("ASSET_MODEL", model))
                    .isInstanceOfSatisfying(
                            com.plant.eam.common.api.BizException.class,
                            e -> assertThat(e.code()).isEqualTo("COMMON-404"));
        } finally {
            org.springframework.security.core.context.SecurityContextHolder.clearContext();
        }
        assertThat(
                        authzJdbc.queryForObject(
                                "select status from sys.file_object where id=?",
                                String.class,
                                file))
                .isEqualTo("ACTIVE");
    }

    @Test
    void wrongBindingReceiptRollsBackActualFileAndModel() throws Exception {
        var f = fixture("WRITE");
        UUID version = template(f), file = uploadedDefaultFile(f);
        var body = request(f).put("attrVersionId", version.toString());
        var values = objectMapper.createObjectNode();
        values.putArray("files").add(file.toString());
        body.set("commonAttrs", values);
        long before = audits();
        doAnswer(
                        call -> {
                            com.plant.eam.attr.spi.AttrDefaultReferenceContext context =
                                    call.getArgument(0);
                            call.callRealMethod();
                            return new com.plant.eam.attr.spi.AttrDefaultReferenceContext(
                                    context.actorId(),
                                    context.classId(),
                                    context.templateVersionId(),
                                    context.fieldType(),
                                    context.values(),
                                    UUID.randomUUID(),
                                    context.retainedValues());
                        })
                .when(
                        org.springframework.test.util.AopTestUtils
                                .<com.plant.eam.attr.spi.AttrDefaultReferenceValidator>
                                        getUltimateTargetObject(fileValidation))
                .bind(any());
        create(f, body).andExpect(status().isForbidden());
        assertThat(models(f)).isZero();
        assertThat(audits()).isEqualTo(before);
        assertThat(
                        authzJdbc.queryForObject(
                                "select status from sys.file_object where id=?",
                                String.class,
                                file))
                .isEqualTo("TEMP");
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.file_ref where file_id=?",
                                Integer.class,
                                file))
                .isZero();
    }

    @Test
    void actualOrganizationDefaultCreatesAndKeepsStoppedOriginalOnUpdate() throws Exception {
        var f = fixture("WRITE", "sys:org:view");
        UUID version = template(f), organization = defaultOrganization(f);
        var body = request(f);
        body.put("attrVersionId", version.toString());
        body.set(
                "commonAttrs",
                objectMapper.createObjectNode().put("organization", organization.toString()));
        var response = create(f, body).andExpect(status().isCreated()).andReturn().getResponse();
        UUID model =
                UUID.fromString(
                        objectMapper.readTree(response.getContentAsString()).path("id").asString());
        authzJdbc.update("update sys.org_unit set status='DISABLED' where id=?", organization);
        var update =
                objectMapper
                        .createObjectNode()
                        .put("version", 0)
                        .put("attrVersionId", version.toString());
        update.set("commonAttrs", body.get("commonAttrs").deepCopy());
        mockMvc.perform(
                        put("/api/v1/asset/models/{id}", model)
                                .session(f.session())
                                .with(csrf())
                                .contentType("application/json")
                                .content(objectMapper.writeValueAsString(update)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.commonAttrs.organization").value(organization.toString()));
        create(f, body)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ORG-037"));
        assertThat(models(f)).isEqualTo(1);
    }

    @Test
    void organizationDefaultRequiresTargetReadWithoutChangingDirectoryAccess() throws Exception {
        var f = fixture("WRITE", "sys:org:view");
        UUID version = template(f), organization = defaultOrganization(f);
        var body = request(f);
        body.put("attrVersionId", version.toString());
        body.set(
                "commonAttrs",
                objectMapper.createObjectNode().put("organization", organization.toString()));
        long before = audits();
        authzJdbc.update(
                "update sys.auth_scope_rule set org_ids=array[?]::uuid[] where role_id=? and 'ORG_UNIT'=any(doc_types)",
                organizationId(f.actor()),
                f.role());
        create(f, body).andExpect(status().isNotFound());
        mockMvc.perform(get("/api/v1/org/units").session(f.session())).andExpect(status().isOk());
        authzJdbc.update(
                "delete from sys.auth_role_permission where role_id=? and permission_code='sys:org:view'",
                f.role());
        create(f, body).andExpect(status().isForbidden());
        assertThat(models(f)).isZero();
        assertThat(audits()).isEqualTo(before);
    }

    @Test
    void organizationReadRevokedAfterAuditRejectsNewDefaultAndRollsBack() throws Exception {
        var f = fixture("WRITE", "sys:org:view", "sys:role:edit");
        UUID version = template(f), organization = defaultOrganization(f);
        var body = request(f);
        body.put("attrVersionId", version.toString());
        body.set(
                "commonAttrs",
                objectMapper.createObjectNode().put("organization", organization.toString()));
        long before = audits();
        UUID rule =
                authzJdbc.queryForObject(
                        "select id from sys.auth_scope_rule where role_id=? and 'ORG_UNIT'=any(doc_types)",
                        UUID.class,
                        f.role());
        doAnswer(
                        call -> {
                            AuditCommand command = call.getArgument(0);
                            var receipt = call.callRealMethod();
                            if ("asset.model.create".equals(command.action()))
                                roleManagement.disableScopeRule(f.role(), rule, 0);
                            return receipt;
                        })
                .when(audit)
                .log(any());
        create(f, body).andExpect(status().isNotFound());
        assertThat(models(f)).isZero();
        assertThat(audits()).isEqualTo(before);
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.auth_scope_rule where role_id=? and 'ORG_UNIT'=any(doc_types)",
                                Integer.class,
                                f.role()))
                .isEqualTo(1);
        assertThat(
                        authzJdbc.queryForObject(
                                "select enabled from sys.auth_scope_rule where id=?",
                                Boolean.class,
                                rule))
                .isTrue();
    }

    @Test
    void actualPersonDefaultCreatesAndKeepsDepartedOriginalOnUpdate() throws Exception {
        var f = fixture("WRITE");
        UUID version = template(f), person = defaultPerson(f);
        var body = request(f);
        body.put("attrVersionId", version.toString());
        body.set("commonAttrs", objectMapper.createObjectNode().put("person", person.toString()));
        var response = create(f, body).andExpect(status().isCreated()).andReturn().getResponse();
        UUID model =
                UUID.fromString(
                        objectMapper.readTree(response.getContentAsString()).path("id").asString());
        authzJdbc.update(
                "update sys.org_person set status='LEFT',left_date=? where id=?",
                java.time.LocalDate.of(2026, 10, 14),
                person);
        var update =
                objectMapper
                        .createObjectNode()
                        .put("version", 0)
                        .put("attrVersionId", version.toString());
        update.set("commonAttrs", body.get("commonAttrs").deepCopy());
        mockMvc.perform(
                        put("/api/v1/asset/models/{id}", model)
                                .session(f.session())
                                .with(csrf())
                                .contentType("application/json")
                                .content(objectMapper.writeValueAsString(update)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.commonAttrs.person").value(person.toString()));
        create(f, body).andExpect(status().isConflict());
        assertThat(models(f)).isEqualTo(1);
    }

    @Test
    void personDefaultRequiresCurrentPermissionAndObjectScope() throws Exception {
        var f = fixture("WRITE");
        UUID version = template(f), person = defaultPerson(f);
        var body = request(f);
        body.put("attrVersionId", version.toString());
        body.set("commonAttrs", objectMapper.createObjectNode().put("person", person.toString()));
        long before = audits();
        authzJdbc.update(
                "delete from sys.auth_scope_rule where role_id=? and 'ORG_PERSON'=any(doc_types)",
                f.role());
        create(f, body).andExpect(status().isNotFound());
        authzJdbc.update(
                "delete from sys.auth_role_permission where role_id=? and permission_code='sys:person:view'",
                f.role());
        create(f, body).andExpect(status().isForbidden());
        assertThat(models(f)).isZero();
        assertThat(audits()).isEqualTo(before);
    }

    @Test
    void departureAfterAuditRejectsNewPersonAndRollsBack() throws Exception {
        var f = fixture("WRITE");
        UUID version = template(f), person = defaultPerson(f);
        var body = request(f);
        body.put("attrVersionId", version.toString());
        body.set("commonAttrs", objectMapper.createObjectNode().put("person", person.toString()));
        long before = audits();
        doAnswer(
                        call -> {
                            AuditCommand command = call.getArgument(0);
                            var receipt = call.callRealMethod();
                            if ("asset.model.create".equals(command.action()))
                                authzJdbc.update(
                                        "update sys.org_person set status='LEFT',left_date=? where id=?",
                                        java.time.LocalDate.of(2026, 10, 14),
                                        person);
                            return receipt;
                        })
                .when(audit)
                .log(any());
        create(f, body).andExpect(status().isConflict());
        assertThat(models(f)).isZero();
        assertThat(audits()).isEqualTo(before);
        assertThat(
                        authzJdbc.queryForObject(
                                "select status from sys.org_person where id=?",
                                String.class,
                                person))
                .isEqualTo("ACTIVE");
    }

    @Test
    void locationDefaultRequiresCurrentPermissionAndTargetScope() throws Exception {
        var f = fixture("WRITE");
        UUID version = template(f), location = defaultLocation(f);
        var body = request(f);
        body.put("attrVersionId", version.toString());
        body.set(
                "commonAttrs",
                objectMapper.createObjectNode().put("location", location.toString()));
        long before = audits();
        authzJdbc.update(
                "delete from sys.auth_scope_rule where role_id=? and 'ASSET_LOCATION'=any(doc_types)",
                f.role());
        create(f, body).andExpect(status().isNotFound());
        authzJdbc.update(
                "delete from sys.auth_role_permission where role_id=? and permission_code='asset:location:view'",
                f.role());
        create(f, body).andExpect(status().isForbidden());
        assertThat(models(f)).isZero();
        assertThat(audits()).isEqualTo(before);
    }

    @Test
    void newLocationOnUpdateCannotBecomeHistoricalDuringAuditCallback() throws Exception {
        var f = fixture("WRITE");
        UUID version = template(f), location = defaultLocation(f);
        var response =
                create(f, request(f)).andExpect(status().isCreated()).andReturn().getResponse();
        UUID model =
                UUID.fromString(
                        objectMapper.readTree(response.getContentAsString()).path("id").asString());
        long beforeAudit = authzJdbc.queryForObject("select count(*) from sys.aud_log", Long.class);
        doAnswer(
                        call -> {
                            AuditCommand command = call.getArgument(0);
                            var receipt = call.callRealMethod();
                            if ("asset.model.update".equals(command.action()))
                                authzJdbc.update(
                                        "update asset.location set status='DISABLED' where id=?",
                                        location);
                            return receipt;
                        })
                .when(audit)
                .log(any());
        var update =
                objectMapper
                        .createObjectNode()
                        .put("version", 0)
                        .put("attrVersionId", version.toString());
        update.set(
                "commonAttrs",
                objectMapper.createObjectNode().put("location", location.toString()));
        mockMvc.perform(
                        put("/api/v1/asset/models/{id}", model)
                                .session(f.session())
                                .with(csrf())
                                .contentType("application/json")
                                .content(objectMapper.writeValueAsString(update)))
                .andExpect(status().isConflict());
        assertThat(
                        authzJdbc.queryForObject(
                                "select common_attrs::text from asset.model where id=?",
                                String.class,
                                model))
                .isEqualTo("{}");
        assertThat(
                        authzJdbc.queryForObject(
                                "select version from asset.model where id=?", Integer.class, model))
                .isZero();
        assertThat(
                        authzJdbc.queryForObject(
                                "select status from asset.location where id=?",
                                String.class,
                                location))
                .isEqualTo("ACTIVE");
        assertThat(authzJdbc.queryForObject("select count(*) from sys.aud_log", Long.class))
                .isEqualTo(beforeAudit);
    }

    UUID defaultEquipment(Fixture f, String state) {
        authzJdbc.update(
                "insert into sys.auth_scope_rule(id,role_id,access,doc_types,org_scope,specialty_scope,specialty_codes,domain_scope,domain_codes,version) values(?,?,'READ',ARRAY['EQUIPMENT']::varchar(40)[],'ALL','SPECIFIED',ARRAY['S-A']::varchar(32)[],'SPECIFIED',ARRAY['D-A']::varchar(32)[],0)",
                UUID.randomUUID(),
                f.role());
        UUID id = UUID.randomUUID();
        authzJdbc.update(
                "insert into asset.equipment(id,equip_code,name,class_id,specialty_code,domain_code,use_status) values(?,?,'默认设备',?,'S-A','D-A',?)",
                id,
                String.format(Locale.ROOT, "EQ%07d", EQUIPMENT_FIXTURE_SEQUENCE.incrementAndGet()),
                f.leaf(),
                state);
        return id;
    }

    @ParameterizedTest
    @ValueSource(strings = {"RUNNING", "STANDBY", "UNDER_REPAIR", "OUTSOURCED"})
    void savesActiveEquipmentDefault(String state) throws Exception {
        var f = fixture("WRITE", "asset:equipment:view");
        UUID target = defaultEquipment(f, state), version = template(f);
        var body = request(f);
        body.put("attrVersionId", version.toString());
        body.set(
                "commonAttrs", objectMapper.createObjectNode().put("equipment", target.toString()));
        create(f, body)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.commonAttrs.equipment").value(target.toString()));
    }

    @ParameterizedTest
    @ValueSource(strings = {"IDLE", "SEALED", "PENDING_SCRAP", "SCRAPPED"})
    void rejectsInactiveEquipmentDefaultWithoutWriting(String state) throws Exception {
        var f = fixture("WRITE", "asset:equipment:view");
        UUID target = defaultEquipment(f, state), version = template(f);
        long before = audits();
        var body = request(f);
        body.put("attrVersionId", version.toString());
        body.set(
                "commonAttrs", objectMapper.createObjectNode().put("equipment", target.toString()));
        create(f, body)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ASSET-019"));
        assertThat(models(f)).isZero();
        assertThat(audits()).isEqualTo(before);
    }

    @Test
    void preservesOriginalEquipmentDefaultAfterTargetIsScrapped() throws Exception {
        var f = fixture("WRITE", "asset:equipment:view");
        UUID target = defaultEquipment(f, "RUNNING"), version = template(f);
        var body = request(f);
        body.put("attrVersionId", version.toString());
        body.set(
                "commonAttrs", objectMapper.createObjectNode().put("equipment", target.toString()));
        UUID model =
                UUID.fromString(
                        objectMapper
                                .readTree(
                                        create(f, body)
                                                .andExpect(status().isCreated())
                                                .andReturn()
                                                .getResponse()
                                                .getContentAsString())
                                .path("id")
                                .asString());
        authzJdbc.update("update asset.equipment set use_status='SCRAPPED' where id=?", target);
        var update =
                objectMapper
                        .createObjectNode()
                        .put("version", 0)
                        .put("attrVersionId", version.toString());
        update.set("commonAttrs", body.path("commonAttrs"));
        mockMvc.perform(
                        put("/api/v1/asset/models/{id}", model)
                                .session(f.session())
                                .with(csrf())
                                .contentType("application/json")
                                .content(objectMapper.writeValueAsString(update)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.commonAttrs.equipment").value(target.toString()));
    }

    @Test
    void equipmentDefaultRequiresTargetPermissionAndCurrentScope() throws Exception {
        var noPermission = fixture("WRITE");
        UUID first = defaultEquipment(noPermission, "RUNNING"),
                firstVersion = template(noPermission);
        var firstBody = request(noPermission);
        firstBody.put("attrVersionId", firstVersion.toString());
        firstBody.set(
                "commonAttrs", objectMapper.createObjectNode().put("equipment", first.toString()));
        long firstAudit = audits();
        create(noPermission, firstBody).andExpect(status().isForbidden());
        assertThat(models(noPermission)).isZero();
        assertThat(audits()).isEqualTo(firstAudit);

        var outside = fixture("WRITE", "asset:equipment:view");
        UUID second = defaultEquipment(outside, "RUNNING"), secondVersion = template(outside);
        UUID foreignClass = classification("D-B", "S-A");
        authzJdbc.update(
                "update asset.equipment set class_id=?,domain_code='D-B' where id=?",
                foreignClass,
                second);
        var secondBody = request(outside);
        secondBody.put("attrVersionId", secondVersion.toString());
        secondBody.set(
                "commonAttrs", objectMapper.createObjectNode().put("equipment", second.toString()));
        long secondAudit = audits();
        create(outside, secondBody).andExpect(status().isNotFound());
        assertThat(models(outside)).isZero();
        assertThat(audits()).isEqualTo(secondAudit);
    }

    @Test
    void auditChangingNewEquipmentTargetToIdleRollsBackAllWrites() throws Exception {
        var f = fixture("WRITE", "asset:equipment:view");
        UUID target = defaultEquipment(f, "RUNNING"), version = template(f);
        long before = audits();
        doAnswer(
                        call -> {
                            AuditCommand command = call.getArgument(0);
                            var receipt = call.callRealMethod();
                            if ("asset.model.create".equals(command.action()))
                                authzJdbc.update(
                                        "update asset.equipment set use_status='IDLE' where id=?",
                                        target);
                            return receipt;
                        })
                .when(audit)
                .log(any());
        var body = request(f);
        body.put("attrVersionId", version.toString());
        body.set(
                "commonAttrs", objectMapper.createObjectNode().put("equipment", target.toString()));
        create(f, body)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ASSET-019"));
        assertThat(models(f)).isZero();
        assertThat(audits()).isEqualTo(before);
        assertThat(
                        authzJdbc.queryForObject(
                                "select use_status from asset.equipment where id=?",
                                String.class,
                                target))
                .isEqualTo("RUNNING");
    }

    @Test
    void savesPartialParametersVersionAndRejectsInvalidValuesWithoutWriting() throws Exception {
        var f = fixture("WRITE");
        UUID version = template(f);
        var body = request(f);
        body.put("attrVersionId", version.toString());
        body.set("commonAttrs", objectMapper.readTree("{\"power\":10}"));
        create(f, body)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.attrVersionId").value(version.toString()))
                .andExpect(jsonPath("$.commonAttrs.power").value(10))
                .andExpect(jsonPath("$.commonAttrs.series").doesNotExist());
        long logs = audits();
        for (String attrs : new String[] {"{\"power\":101}", "{\"typo\":1}"}) {
            var invalid = request(f);
            invalid.put("attrVersionId", version.toString());
            invalid.set("commonAttrs", objectMapper.readTree(attrs));
            create(f, invalid).andExpect(status().isUnprocessableEntity());
        }
        var missing = request(f);
        missing.set("commonAttrs", objectMapper.readTree("{\"power\":10}"));
        create(f, missing).andExpect(status().isUnprocessableEntity());
        var stale = request(f);
        stale.put("attrVersionId", UUID.randomUUID().toString());
        create(f, stale).andExpect(status().isConflict());
        assertThat(models(f)).isEqualTo(1);
        assertThat(audits()).isEqualTo(logs);
    }

    @Test
    void stoppedManufacturerAndAncestorCannotGainNewModelsAndHistoryStays() throws Exception {
        var f = fixture("WRITE");
        var original = request(f);
        create(f, original).andExpect(status().isCreated());
        authzJdbc.update(
                "update asset.manufacturer set enabled=false where id=?", f.manufacturer());
        create(f, request(f)).andExpect(status().isConflict());
        assertThat(
                        authzJdbc.queryForObject(
                                "select enabled from asset.model where manufacturer_id=?",
                                Boolean.class,
                                f.manufacturer()))
                .isTrue();
        authzJdbc.update("update asset.manufacturer set enabled=true where id=?", f.manufacturer());
        authzJdbc.update("update asset.equip_class set enabled=false where id=?", f.root());
        create(f, request(f)).andExpect(status().isConflict());
        assertThat(models(f)).isEqualTo(1);
    }

    @Test
    void scopeLeafAndMissingManufacturerAreCheckedBeforeWriting() throws Exception {
        var f = fixture("WRITE");
        var foreign = request(f);
        foreign.put("classId", classification("D-A", "S-B").toString());
        create(f, foreign).andExpect(status().isNotFound());
        var root = request(f);
        root.put("classId", f.root().toString());
        create(f, root).andExpect(status().isUnprocessableEntity());
        var missing = request(f);
        missing.put("manufacturerId", UUID.randomUUID().toString());
        create(f, missing).andExpect(status().isNotFound());
        assertThat(models(f)).isZero();
        var read = fixture("READ");
        create(read, request(read)).andExpect(status().isNotFound());
        assertThat(models(read)).isZero();
    }

    @Test
    void duplicatesAndInternalUnknownFieldsAreRejected() throws Exception {
        var f = fixture("WRITE");
        var body = request(f);
        create(f, body).andExpect(status().isCreated());
        create(f, body).andExpect(status().isConflict());
        long logs = audits();
        for (String key : new String[] {"enabled", "version", "createdBy", "scope"}) {
            var invalid = request(f);
            invalid.put(key, "unsupported");
            create(f, invalid).andExpect(status().isBadRequest());
        }
        assertThat(models(f)).isEqualTo(1);
        assertThat(audits()).isEqualTo(logs);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void actualAuditFailureOrNullIdRollsBackModelAndAudit(boolean nullId) throws Exception {
        var f = fixture("WRITE");
        long logs = audits();
        doAnswer(
                        call -> {
                            AuditCommand c = call.getArgument(0);
                            Object id = call.callRealMethod();
                            if ("asset.model.create".equals(c.action())) {
                                if (nullId) return null;
                                throw new IllegalStateException("受控审计失败");
                            }
                            return id;
                        })
                .when(audit)
                .log(any());
        create(f, request(f)).andExpect(status().isInternalServerError());
        assertThat(models(f)).isZero();
        assertThat(audits()).isEqualTo(logs);
    }

    @Test
    void incorrectSuccessReceiptCannotDropParameters() throws Exception {
        var f = fixture("WRITE");
        var body = request(f);
        body.set("commonAttrs", objectMapper.readTree("{\"power\":10}"));
        long logs = audits();
        doReturn(
                        new ClassTemplateDefaultsResult(
                                null,
                                objectMapper.createObjectNode(),
                                new ValidationResult(true, List.of())))
                .when(
                        org.springframework.test.util.AopTestUtils
                                .<ClassTemplateDefaultsApi>getUltimateTargetObject(
                                        parameterValidation))
                .validate(eq(f.leaf()), isNull(), any());
        create(f, body).andExpect(status().isForbidden());
        assertThat(models(f)).isZero();
        assertThat(audits()).isEqualTo(logs);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void controlledRevocationOrIdentitySwitchAfterRealAuditRollsBack(boolean switchesIdentity)
            throws Exception {
        var f = fixture("WRITE");
        long logs = audits();
        doAnswer(
                        call -> {
                            AuditCommand c = call.getArgument(0);
                            Object id = call.callRealMethod();
                            if ("asset.model.create".equals(c.action())) {
                                if (switchesIdentity) {
                                    var principal =
                                            new UserPrincipal(
                                                    UUID.randomUUID(),
                                                    null,
                                                    null,
                                                    "受控身份切换",
                                                    false,
                                                    List.of(
                                                            "asset:model:edit",
                                                            "asset:class:view"));
                                    org.springframework.security.core.context.SecurityContextHolder
                                            .getContext()
                                            .setAuthentication(
                                                    new org.springframework.security.authentication
                                                            .UsernamePasswordAuthenticationToken(
                                                            principal,
                                                            "",
                                                            principal.getAuthorities()));
                                } else
                                    authzJdbc.update(
                                            "delete from sys.auth_role_permission where role_id=? and permission_code='asset:model:edit'",
                                            f.role());
                            }
                            return id;
                        })
                .when(audit)
                .log(any());
        create(f, request(f)).andExpect(status().isForbidden());
        assertThat(models(f)).isZero();
        assertThat(audits()).isEqualTo(logs);
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.auth_role_permission where role_id=? and permission_code='asset:model:edit'",
                                Integer.class,
                                f.role()))
                .isEqualTo(1);
    }
}
