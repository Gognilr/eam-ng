package com.plant.eam.asset.scenario;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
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
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.ResultActions;

@DemoIntegrationTest
@DisplayName("AC-ASSET-012 Q-463型号参数备注维护，真实IAM/HTTP/嵌入PG及受控回调")
class AC_ASSET_012_ModelMaintenanceTest extends AuthzScenarioSupport {
    @MockitoSpyBean(name = "auditHashService")
    AuditApi audit;

    @MockitoSpyBean(name = "classTemplateDefaultsService")
    ClassTemplateDefaultsApi defaults;

    boolean restoreCatalogs;

    @AfterEach
    void restore() {
        if (restoreCatalogs) {
            authzJdbc.update("update asset.asset_domain set enabled=true where code='D-A'");
            authzJdbc.update(
                    "update sys.cfg_dict_item set enabled=true where type_code='SPECIALTY' and code='S-A'");
        }
    }

    record Fixture(
            UUID root,
            UUID leaf,
            UUID manufacturer,
            UUID model,
            UUID oldVersion,
            UUID currentVersion,
            UUID role,
            MockHttpSession session) {}

    Fixture fixture(String access) throws Exception {
        var user = createDemoUsers();
        UUID role = authorRoleId(user);
        authzJdbc.update(
                "insert into sys.auth_role_permission(role_id,permission_code) values(?,'asset:class:view'),(?,'asset:model:edit')",
                role,
                role);
        authzJdbc.update(
                "insert into sys.auth_scope_rule(id,role_id,access,doc_types,org_scope,specialty_scope,specialty_codes,domain_scope,domain_codes,version) values(?,?,?,ARRAY['ASSET_CLASS']::varchar(40)[],'ALL','SPECIFIED',ARRAY['S-A']::varchar(32)[],'SPECIFIED',ARRAY['D-A']::varchar(32)[],0)",
                UUID.randomUUID(),
                role,
                access);
        ClassificationCatalogFixtures.enable(authzJdbc, "D-A", "S-A");
        UUID root = UUID.randomUUID(), parent = null, leaf = null;
        String path = "/";
        for (int level = 1; level <= 3; level++) {
            UUID id = level == 1 ? root : UUID.randomUUID();
            path += id + "/";
            authzJdbc.update(
                    "insert into asset.equip_class(id,parent_id,path,level,code,name,domain_code,specialty_code) values(?,?,?,?,?,'维护分类','D-A','S-A')",
                    id,
                    parent,
                    path,
                    level,
                    id.toString());
            parent = id;
            leaf = id;
        }
        UUID manufacturer = UUID.randomUUID(), model = UUID.randomUUID();
        authzJdbc.update(
                "insert into asset.manufacturer(id,name) values(?,?)",
                manufacturer,
                "维护厂家" + manufacturer);
        // 存量退役版本及当前发布版本的显式SQL夹具，不当真实发布/迁移联调证据。
        UUID template = UUID.randomUUID(),
                oldVersion = UUID.randomUUID(),
                currentVersion = UUID.randomUUID();
        authzJdbc.update(
                "insert into sys.attr_template(id,code,name,target_kind,target_ref) values(?,?,'维护模板','EQUIP_CLASS',?)",
                template,
                "MAINT_" + template,
                leaf.toString());
        authzJdbc.update(
                "insert into sys.attr_template_version(id,template_id,version_no,status,definition) values(?,?,1,'RETIRED',cast(? as jsonb)),(?,?,2,'PUBLISHED',cast(? as jsonb))",
                oldVersion,
                template,
                "{\"fields\":[{\"code\":\"historicValue\",\"name\":\"旧值\",\"type\":\"NUMBER\"}]}",
                currentVersion,
                template,
                "{\"fields\":[{\"code\":\"power\",\"name\":\"功率\",\"type\":\"NUMBER\",\"required\":true,\"min\":0,\"max\":100},{\"code\":\"series\",\"name\":\"系列\",\"type\":\"TEXT\",\"required\":true}]}");
        authzJdbc.update(
                "update sys.attr_template set current_version_id=? where id=?",
                currentVersion,
                template);
        authzJdbc.update(
                "insert into asset.model(id,manufacturer_id,model_no,class_id,enabled,version,common_attrs,attr_version_id,remark) values(?,?,?,?,false,4,cast(? as jsonb),?,'存量备注')",
                model,
                manufacturer,
                "M_" + model,
                leaf,
                "{\"historicValue\":12}",
                oldVersion);
        return new Fixture(
                root,
                leaf,
                manufacturer,
                model,
                oldVersion,
                currentVersion,
                role,
                login(user.authorUsername(), user.authorPassword()));
    }

    String url(Fixture f) {
        return "/api/v1/asset/models/" + f.model();
    }

    ResultActions update(Fixture f, String body) throws Exception {
        return mockMvc.perform(
                put(url(f))
                        .session(f.session())
                        .with(csrf())
                        .contentType("application/json")
                        .content(body));
    }

    long audits(Fixture f) {
        return authzJdbc.queryForObject(
                "select count(*) from sys.aud_log where action='asset.model.update' and doc_id=?",
                Long.class,
                f.model());
    }

    void unchanged(Fixture f, long logs) {
        assertThat(
                        authzJdbc.queryForObject(
                                "select version=4 and not enabled and manufacturer_id=? and class_id=? and model_no=? and attr_version_id=? and common_attrs=cast(? as jsonb) and remark='存量备注' from asset.model where id=?",
                                Boolean.class,
                                f.manufacturer(),
                                f.leaf(),
                                "M_" + f.model(),
                                f.oldVersion(),
                                "{\"historicValue\":12}",
                                f.model()))
                .isTrue();
        assertThat(audits(f)).isEqualTo(logs);
    }

    @Test
    void remarksOnlyPreservesRetiredParametersWithStoppedReferences() throws Exception {
        var f = fixture("WRITE");
        authzJdbc.update(
                "update asset.manufacturer set enabled=false where id=?", f.manufacturer());
        authzJdbc.update("update asset.equip_class set enabled=false where id=?", f.root());
        restoreCatalogs = true;
        authzJdbc.update("update asset.asset_domain set enabled=false where code='D-A'");
        authzJdbc.update(
                "update sys.cfg_dict_item set enabled=false where type_code='SPECIALTY' and code='S-A'");
        update(f, "{\"version\":4,\"remark\":\"修正历史备注\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(5))
                .andExpect(jsonPath("$.attrVersionId").value(f.oldVersion().toString()))
                .andExpect(jsonPath("$.commonAttrs.historicValue").value(12))
                .andExpect(jsonPath("$.remark").value("修正历史备注"))
                .andExpect(jsonPath("$.enabled").value(false))
                .andExpect(jsonPath("$.availableActions[?(@.code == 'edit')]").isNotEmpty());
        assertThat(
                        authzJdbc.queryForObject(
                                "select version=5 and not enabled and manufacturer_id=? and class_id=? and model_no=? and updated_by is not null and updated_at is not null from asset.model where id=?",
                                Boolean.class,
                                f.manufacturer(),
                                f.leaf(),
                                "M_" + f.model(),
                                f.model()))
                .isTrue();
        assertThat(audits(f)).isEqualTo(1);
    }

    @Test
    void controlledAuditCannotChangeCreationMetadata() throws Exception {
        var f = fixture("WRITE");
        var before = authzJdbc.queryForMap("select * from asset.model where id=?", f.model());
        long beforeAudits = audits(f);
        doAnswer(
                        call -> {
                            var receipt = call.callRealMethod();
                            authzJdbc.update(
                                    "update asset.model set created_by=?,created_at=created_at+interval '1 hour' where id=?",
                                    UUID.randomUUID(),
                                    f.model());
                            return receipt;
                        })
                .when(audit)
                .log(any());
        update(f, "{\"version\":4,\"remark\":\"维护备注须保留创建信息\"}").andExpect(status().isForbidden());
        assertThat(authzJdbc.queryForMap("select * from asset.model where id=?", f.model()))
                .isEqualTo(before);
        assertThat(audits(f)).isEqualTo(beforeAudits);
    }

    @Test
    void editsPartialCurrentDefaultsAndDistinguishesOmissionFromExplicitClearing()
            throws Exception {
        var f = fixture("WRITE");
        authzJdbc.update(
                "update asset.manufacturer set enabled=false where id=?", f.manufacturer());
        update(
                        f,
                        "{\"version\":4,\"commonAttrs\":{\"power\":10},\"attrVersionId\":\""
                                + f.currentVersion()
                                + "\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(5))
                .andExpect(jsonPath("$.commonAttrs.power").value(10))
                .andExpect(jsonPath("$.commonAttrs.series").doesNotExist())
                .andExpect(jsonPath("$.attrVersionId").value(f.currentVersion().toString()))
                .andExpect(jsonPath("$.remark").value("存量备注"));
        update(f, "{\"version\":5,\"remark\":null}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.remark").doesNotExist())
                .andExpect(jsonPath("$.commonAttrs.power").value(10));
        update(f, "{\"version\":6,\"commonAttrs\":null}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(7))
                .andExpect(jsonPath("$.attrVersionId").doesNotExist());
        assertThat(
                        authzJdbc.queryForObject(
                                "select common_attrs='{}'::jsonb and attr_version_id is null and remark is null and not enabled and manufacturer_id=? and class_id=? and model_no=? from asset.model where id=?",
                                Boolean.class,
                                f.manufacturer(),
                                f.leaf(),
                                "M_" + f.model(),
                                f.model()))
                .isTrue();
        assertThat(audits(f)).isEqualTo(3);
    }

    @Test
    void identityFieldsInvalidInputsAndStaleVersionsCannotWrite() throws Exception {
        var f = fixture("WRITE");
        long logs = audits(f);
        for (String field :
                new String[] {
                    "manufacturerId",
                    "modelNo",
                    "classId",
                    "enabled",
                    "parametersProvided",
                    "remarkProvided"
                }) {
            update(f, "{\"version\":4,\"remark\":\"不能写\",\"" + field + "\":\"客户端声明\"}")
                    .andExpect(status().isBadRequest());
            unchanged(f, logs);
        }
        for (String body :
                new String[] {
                    "{\"version\":4}",
                    "{\"version\":4,\"attrVersionId\":null}",
                    "{\"version\":-1,\"remark\":\"不能写\"}",
                    "{\"remark\":\"不能写\"}",
                    "{\"version\":4,\"remark\":\"" + "长".repeat(301) + "\"}"
                }) {
            update(f, body).andExpect(status().isBadRequest());
            unchanged(f, logs);
        }
        update(f, "{\"version\":3,\"remark\":\"不能写\"}").andExpect(status().isConflict());
        unchanged(f, logs);
        for (String values : new String[] {"{\"power\":101}", "{\"unknown\":1}", "[]"}) {
            update(
                            f,
                            "{\"version\":4,\"commonAttrs\":"
                                    + values
                                    + ",\"attrVersionId\":\""
                                    + f.currentVersion()
                                    + "\"}")
                    .andExpect(status().isUnprocessableEntity());
            unchanged(f, logs);
        }
        update(f, "{\"version\":4,\"commonAttrs\":{\"power\":10}}")
                .andExpect(status().isUnprocessableEntity());
        unchanged(f, logs);
        update(
                        f,
                        "{\"version\":4,\"commonAttrs\":{\"historicValue\":12},\"attrVersionId\":\""
                                + f.oldVersion()
                                + "\"}")
                .andExpect(status().isConflict());
        unchanged(f, logs);
    }

    @Test
    void readScopeCannotEditAndOutsideScopeIs404() throws Exception {
        var f = fixture("READ");
        mockMvc.perform(get(url(f)).session(f.session()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.availableActions").isEmpty());
        update(f, "{\"version\":4,\"remark\":\"不能写\"}").andExpect(status().isNotFound());
        unchanged(f, 0);
        authzJdbc.update(
                "update sys.auth_scope_rule set domain_codes=ARRAY['OTHER']::varchar(32)[] where role_id=? and doc_types=ARRAY['ASSET_CLASS']::varchar(40)[]",
                f.role());
        update(f, "{\"version\":4,\"remark\":\"不能写\"}").andExpect(status().isNotFound());
        unchanged(f, 0);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void auditFailureOrEmptyReceiptRollsBack(boolean emptyReceipt) throws Exception {
        var f = fixture("WRITE");
        long logs = audits(f);
        doAnswer(
                        call -> {
                            AuditCommand c = call.getArgument(0);
                            Object result = call.callRealMethod();
                            if (!"asset.model.update".equals(c.action())) return result;
                            if (emptyReceipt) return null;
                            throw new IllegalStateException("受控审计故障");
                        })
                .when(audit)
                .log(any());
        update(f, "{\"version\":4,\"remark\":\"不能写\"}").andExpect(status().isInternalServerError());
        unchanged(f, logs);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void controlledRevocationOrIdentitySwitchAfterActualAuditRollsBack(boolean switchIdentity)
            throws Exception {
        var f = fixture("WRITE");
        long logs = audits(f);
        doAnswer(
                        call -> {
                            AuditCommand c = call.getArgument(0);
                            Object result = call.callRealMethod();
                            if ("asset.model.update".equals(c.action())) {
                                if (switchIdentity) {
                                    var p =
                                            new UserPrincipal(
                                                    UUID.randomUUID(),
                                                    null,
                                                    null,
                                                    "受控身份",
                                                    false,
                                                    List.of(
                                                            "asset:model:edit",
                                                            "asset:class:view"));
                                    SecurityContextHolder.getContext()
                                            .setAuthentication(
                                                    new UsernamePasswordAuthenticationToken(
                                                            p, "", p.getAuthorities()));
                                } else
                                    authzJdbc.update(
                                            "delete from sys.auth_role_permission where role_id=? and permission_code='asset:model:edit'",
                                            f.role());
                            }
                            return result;
                        })
                .when(audit)
                .log(any());
        update(f, "{\"version\":4,\"remark\":\"不能写\"}").andExpect(status().isForbidden());
        unchanged(f, logs);
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.auth_role_permission where role_id=? and permission_code='asset:model:edit'",
                                Long.class,
                                f.role()))
                .isEqualTo(1);
    }

    @Test
    void wrongSuccessfulParameterReceiptCannotAlterInput() throws Exception {
        var f = fixture("WRITE");
        long logs = audits(f);
        doReturn(
                        new ClassTemplateDefaultsResult(
                                f.currentVersion(),
                                objectMapper.readTree("{\"power\":99}"),
                                new ValidationResult(true, List.of())))
                .when(
                        org.springframework.test.util.AopTestUtils
                                .<ClassTemplateDefaultsApi>getUltimateTargetObject(defaults))
                .validate(eq(f.leaf()), eq(f.currentVersion()), any());
        update(
                        f,
                        "{\"version\":4,\"commonAttrs\":{\"power\":10},\"attrVersionId\":\""
                                + f.currentVersion()
                                + "\"}")
                .andExpect(status().isForbidden());
        unchanged(f, logs);
    }
}
