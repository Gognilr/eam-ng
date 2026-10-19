package com.plant.eam.asset.scenario;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.plant.eam.asset.support.ClassificationCatalogFixtures;
import com.plant.eam.attr.api.AttrTemplateApi;
import com.plant.eam.attr.api.ClassTemplateDefaultsApi;
import com.plant.eam.authz.support.AuthzScenarioSupport;
import com.plant.eam.common.api.BizException;
import com.plant.eam.support.DemoIntegrationTest;
import java.util.UUID;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.annotation.Transactional;

@DemoIntegrationTest
@Transactional
@DisplayName("AC-ASSET-012 型号部分默认参数，真实IAM上下文/嵌入PG；非型号写入验收")
class AC_ASSET_012_ModelTemplateDefaultsTest extends AuthzScenarioSupport {
    @Autowired(required = false)
    ClassTemplateDefaultsApi defaults;

    @Autowired AttrTemplateApi templates;

    record Fixture(UUID leaf, UUID role, MockHttpSession session) {}

    Fixture fixture(String access) throws Exception {
        ClassificationCatalogFixtures.enable(authzJdbc, "D", "S");
        assertThat(defaults).as("attr拥有部分默认值API必须存在").isNotNull();
        var user = createDemoUsers();
        UUID role = authorRoleId(user),
                root = UUID.randomUUID(),
                mid = UUID.randomUUID(),
                leaf = UUID.randomUUID();
        for (String p :
                new String[] {
                    "asset:model:edit",
                    "asset:class:view",
                    "sys:attr:edit",
                    "sys:attr:publish",
                    "sys:attr:view"
                })
            authzJdbc.update(
                    "insert into sys.auth_role_permission(role_id,permission_code) values(?,?)",
                    role,
                    p);
        authzJdbc.update(
                "insert into sys.auth_scope_rule(id,role_id,access,doc_types,org_scope,specialty_scope,domain_scope,version) values(?,?,?,ARRAY['ASSET_CLASS']::varchar(40)[],'ALL','ALL','ALL',0)",
                UUID.randomUUID(),
                role,
                access);
        authzJdbc.update(
                "insert into asset.equip_class(id,parent_id,path,level,code,name,domain_code,specialty_code) values(?,null,?,1,?,'专业','D','S'),(?,?,?,2,?,'大类','D','S'),(?,?,?,3,?,'子类','D','S')",
                root,
                "/" + root + "/",
                root.toString(),
                mid,
                root,
                "/" + root + "/" + mid + "/",
                mid.toString(),
                leaf,
                mid,
                "/" + root + "/" + mid + "/" + leaf + "/",
                leaf.toString());
        return new Fixture(leaf, role, login(user.authorUsername(), user.authorPassword()));
    }

    void trusted(Fixture f) {
        SecurityContextHolder.setContext(
                (SecurityContext) f.session().getAttribute("SPRING_SECURITY_CONTEXT"));
    }

    UUID template(Fixture f) throws Exception {
        authzJdbc.update(
                "insert into sys.auth_role_permission(role_id,permission_code) values(?,'asset:class:edit')",
                f.role());
        var body = objectMapper.createObjectNode();
        body.put("code", "DEFAULT_" + UUID.randomUUID().toString().replace("-", ""));
        body.put("name", "型号默认参数模板");
        body.put("targetKind", "EQUIP_CLASS");
        body.put("targetRef", f.leaf().toString());
        body.set(
                "definition",
                objectMapper.readTree(
                        """
            {"fields":[
              {"code":"power","name":"功率","type":"NUMBER","required":true,"min":0,"max":100,"precision":1,"default":10},
              {"code":"series","name":"系列","type":"TEXT","required":true},
              {"code":"seal","name":"密封","type":"ENUM","options":[{"code":"MECH","name":"机械"}]},
              {"code":"pressure","name":"压力","type":"NUMBER","paired":{"sides":[{"code":"shell","name":"壳程"},{"code":"tube","name":"管程"}]}},
              {"code":"equipment","name":"设备引用","type":"REF_EQUIPMENT"},
              {"code":"location","name":"位置引用","type":"REF_LOCATION"},
              {"code":"organization","name":"组织引用","type":"REF_ORG"},
              {"code":"person","name":"人员引用","type":"REF_PERSON"},
              {"code":"attachments","name":"附件引用","type":"FILE"}
            ]}
            """));
        var response =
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
                        objectMapper.readTree(response).get("versions").get(0).get("id").asText());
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

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void partialValuesDoNotFillMissingRequiredOrDefaults() throws Exception {
        var f = fixture("WRITE");
        UUID version = template(f);
        trusted(f);
        long audit = authzJdbc.queryForObject("select count(*) from sys.aud_log", Long.class);
        String definition =
                authzJdbc.queryForObject(
                        "select definition::text from sys.attr_template_version where id=?",
                        String.class,
                        version);
        var result =
                defaults.validate(f.leaf(), version, objectMapper.readTree("{\"series\":\"系列\"}"));
        assertThat(result.validation().valid()).isTrue();
        assertThat(result.values().toString()).isEqualTo("{\"series\":\"系列\"}");
        assertThat(result.templateVersionId()).isEqualTo(version);
        assertThat(templates.validate(version, result.values(), false).valid()).isFalse();
        assertThat(templates.validate(version, result.values(), false).errors())
                .extracting(e -> e.fieldPath())
                .contains("power");
        assertThat(authzJdbc.queryForObject("select count(*) from sys.aud_log", Long.class))
                .isEqualTo(audit);
        assertThat(
                        authzJdbc.queryForObject(
                                "select definition::text from sys.attr_template_version where id=?",
                                String.class,
                                version))
                .isEqualTo(definition);
        assertThat(authzJdbc.queryForObject("select count(*) from asset.model", Integer.class))
                .isZero();
    }

    @Test
    void suppliedValuesAndUnknownKeysAreStrictlyRejected() throws Exception {
        var f = fixture("WRITE");
        UUID version = template(f);
        trusted(f);
        for (String values :
                new String[] {
                    "{\"power\":101}",
                    "{\"power\":1.23}",
                    "{\"power\":\"10\"}",
                    "{\"power\":null}",
                    "{\"series\":\"\"}",
                    "{\"seal\":\"BAD\"}",
                    "{\"typo\":1}",
                    "{\"pressure\":{\"shell\":1,\"unknown\":2}}",
                    "[]"
                }) {
            var result = defaults.validate(f.leaf(), version, objectMapper.readTree(values));
            assertThat(result.validation().valid()).as(values).isFalse();
            assertThat(result.validation().errors()).isNotEmpty();
            assertThat(result.values()).isNull();
        }
    }

    @Test
    void noVersionOnlyPermitsEmptyParametersAndExplicitStaleVersionIsRejected() throws Exception {
        var f = fixture("WRITE");
        trusted(f);
        var empty = defaults.validate(f.leaf(), null, null);
        assertThat(empty.validation().valid()).isTrue();
        assertThat(empty.values().isEmpty()).isTrue();
        assertThat(empty.templateVersionId()).isNull();
        assertThat(
                        defaults.validate(
                                        f.leaf(), null, objectMapper.readTree("{\"series\":\"A\"}"))
                                .validation()
                                .valid())
                .isFalse();
        assertThatThrownBy(
                        () ->
                                defaults.validate(
                                        f.leaf(),
                                        UUID.randomUUID(),
                                        objectMapper.createObjectNode()))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.code()).isEqualTo("ATTR-005"));
    }

    @Test
    void emptyParametersStillRequireWritableClass() throws Exception {
        var f = fixture("READ");
        trusted(f);
        assertThatThrownBy(() -> defaults.validate(f.leaf(), null, null))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.code()).isEqualTo("COMMON-404"));
    }

    @Test
    void resultCopiesInputAndReturnedJson() throws Exception {
        var f = fixture("WRITE");
        UUID version = template(f);
        trusted(f);
        var input = objectMapper.createObjectNode().put("power", 2.5);
        var result = defaults.validate(f.leaf(), version, input);
        assertThat(result.validation().valid()).isTrue();
        input.put("power", 99);
        ((tools.jackson.databind.node.ObjectNode) result.values()).put("power", 88);
        assertThat(result.values().get("power").asDouble()).isEqualTo(2.5);
        assertThatThrownBy(() -> result.validation().errors().add(null))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void missingReferenceOwnershipProviderCannotAcceptUuidSyntaxOnly() throws Exception {
        var f = fixture("WRITE");
        UUID version = template(f);
        trusted(f);
        for (String key :
                new String[] {"equipment", "location", "organization", "person", "attachments"}) {
            var input = objectMapper.createObjectNode();
            if ("attachments".equals(key)) input.putArray(key).add(UUID.randomUUID().toString());
            else input.put(key, UUID.randomUUID().toString());
            var result = defaults.validate(f.leaf(), version, input);
            assertThat(result.validation().valid()).as(key).isFalse();
            assertThat(result.validation().errors())
                    .extracting(e -> e.code())
                    .contains("REFERENCE_VALIDATION_UNAVAILABLE");
            assertThat(result.values()).isNull();
        }
        var empty =
                defaults.validate(
                        f.leaf(),
                        version,
                        objectMapper.readTree("{\"person\":null,\"attachments\":[]}"));
        assertThat(empty.validation().valid()).isTrue();
    }
}
