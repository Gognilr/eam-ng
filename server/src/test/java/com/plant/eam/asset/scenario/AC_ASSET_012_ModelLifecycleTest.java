package com.plant.eam.asset.scenario;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.plant.eam.asset.support.ClassificationCatalogFixtures;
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

@DemoIntegrationTest
@DisplayName("AC-ASSET-012 Q-478型号启停保留旧参数版本，真实IAM/HTTP/嵌入PG与受控审计回调")
class AC_ASSET_012_ModelLifecycleTest extends AuthzScenarioSupport {
    @MockitoSpyBean(name = "auditHashService")
    AuditApi audit;

    boolean restoreDomain, restoreSpecialty;

    @AfterEach
    void restoreStoppedCatalogFixture() {
        if (restoreDomain)
            authzJdbc.update("update asset.asset_domain set enabled=true where code='D-A'");
        if (restoreSpecialty)
            authzJdbc.update(
                    "update sys.cfg_dict_item set enabled=true where type_code='SPECIALTY' and code='S-A'");
    }

    record Fixture(
            UUID root,
            UUID leaf,
            UUID manufacturer,
            UUID model,
            UUID oldVersion,
            UUID actor,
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
        UUID root = UUID.randomUUID(), middle = UUID.randomUUID(), leaf = UUID.randomUUID();
        UUID parent = null;
        String path = "/";
        for (int level = 1; level <= 3; level++) {
            UUID id = level == 1 ? root : level == 2 ? middle : leaf;
            path += id + "/";
            authzJdbc.update(
                    "insert into asset.equip_class(id,parent_id,path,level,code,name,domain_code,specialty_code) values(?,?,?,?,?,'启停分类','D-A','S-A')",
                    id,
                    parent,
                    path,
                    level,
                    id.toString());
            parent = id;
        }
        UUID manufacturer = UUID.randomUUID(), model = UUID.randomUUID();
        authzJdbc.update(
                "insert into asset.manufacturer(id,name) values(?,?)",
                manufacturer,
                "启停厂家" + manufacturer);
        // 明确的存量版本SQL夹具：旧版已退役，当前发布字段不同，不冒称模板发布/迁移联调。
        UUID template = UUID.randomUUID(),
                oldVersion = UUID.randomUUID(),
                currentVersion = UUID.randomUUID();
        authzJdbc.update(
                "insert into sys.attr_template(id,code,name,target_kind,target_ref) values(?,?,'存量模板','EQUIP_CLASS',?)",
                template,
                "LIFECYCLE_" + template,
                leaf.toString());
        authzJdbc.update(
                "insert into sys.attr_template_version(id,template_id,version_no,status,definition) values(?,?,1,'RETIRED',cast(? as jsonb)),(?,?,2,'PUBLISHED',cast(? as jsonb))",
                oldVersion,
                template,
                "{\"fields\":[{\"code\":\"historicValue\",\"name\":\"旧值\",\"type\":\"NUMBER\"}]}",
                currentVersion,
                template,
                "{\"fields\":[{\"code\":\"newRequired\",\"name\":\"新必填\",\"type\":\"TEXT\",\"required\":true}]}");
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
        var session = login(user.authorUsername(), user.authorPassword());
        UUID actor =
                ((UserPrincipal)
                                ((SecurityContext) session.getAttribute("SPRING_SECURITY_CONTEXT"))
                                        .getAuthentication()
                                        .getPrincipal())
                        .userId();
        return new Fixture(root, leaf, manufacturer, model, oldVersion, actor, role, session);
    }

    org.springframework.test.web.servlet.ResultActions action(Fixture f, String action, String body)
            throws Exception {
        return mockMvc.perform(
                post("/api/v1/asset/models/{id}/actions/{action}", f.model(), action)
                        .session(f.session())
                        .with(csrf())
                        .contentType("application/json")
                        .content(body));
    }

    long audits() {
        return authzJdbc.queryForObject(
                "select count(*) from sys.aud_log where action in ('asset.model.enable','asset.model.disable')",
                Long.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"identity", "metadata"})
    void controlledAuditCannotChangeRetainedFields(String field) throws Exception {
        var f = fixture("WRITE");
        var before = authzJdbc.queryForMap("select * from asset.model where id=?", f.model());
        long beforeAudits = audits();
        doAnswer(
                        call -> {
                            AuditCommand command = call.getArgument(0);
                            var receipt = call.callRealMethod();
                            if ("asset.model.enable".equals(command.action())) {
                                if ("identity".equals(field))
                                    authzJdbc.update(
                                            "update asset.model set model_no='受控改写编号' where id=?",
                                            f.model());
                                else
                                    authzJdbc.update(
                                            "update asset.model set remark='受控改写备注',created_by=?,updated_by=?,updated_at=updated_at+interval '1 hour' where id=?",
                                            UUID.randomUUID(),
                                            UUID.randomUUID(),
                                            f.model());
                            }
                            return receipt;
                        })
                .when(audit)
                .log(any());
        action(f, "enable", "{\"version\":4,\"reason\":\"保留旧参数及型号信息\"}")
                .andExpect(status().isForbidden());
        assertThat(authzJdbc.queryForMap("select * from asset.model where id=?", f.model()))
                .isEqualTo(before);
        assertThat(audits()).isEqualTo(beforeAudits);
    }

    void retained(Fixture f, boolean enabled, int version) throws Exception {
        mockMvc.perform(get("/api/v1/asset/models/{id}", f.model()).session(f.session()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(enabled))
                .andExpect(jsonPath("$.version").value(version))
                .andExpect(jsonPath("$.commonAttrs.historicValue").value(12))
                .andExpect(jsonPath("$.commonAttrs.newRequired").doesNotExist())
                .andExpect(jsonPath("$.attrVersionId").value(f.oldVersion().toString()))
                .andExpect(jsonPath("$.manufacturerId").value(f.manufacturer().toString()))
                .andExpect(jsonPath("$.classId").value(f.leaf().toString()))
                .andExpect(jsonPath("$.remark").value("存量备注"));
    }

    @Test
    void enablesOldVersionWithoutMigrationAndDisablesWithVersionAndActualAudit() throws Exception {
        var f = fixture("WRITE");
        long before = audits();
        var oldDefinition =
                authzJdbc.queryForObject(
                        "select definition::text from sys.attr_template_version where id=?",
                        String.class,
                        f.oldVersion());
        action(f, "enable", "{\"version\":4,\"reason\":\"恢复目录引用\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(true))
                .andExpect(jsonPath("$.version").value(5))
                .andExpect(jsonPath("$.updatedBy").value(f.actor().toString()))
                .andExpect(jsonPath("$.updatedAt").isNotEmpty())
                .andExpect(jsonPath("$.availableActions[0].code").value("disable"));
        retained(f, true, 5);
        mockMvc.perform(
                        get("/api/v1/asset/models")
                                .param("classId", f.leaf().toString())
                                .session(f.session()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].availableActions[0].code").value("disable"));
        action(f, "disable", "{\"version\":5,\"reason\":\"停用保留历史\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.availableActions[0].code").value("enable"));
        retained(f, false, 6);
        assertThat(audits()).isEqualTo(before + 2);
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.aud_log where doc_id=? and operator_id=? and category='BUSINESS' and action in ('asset.model.enable','asset.model.disable')",
                                Long.class,
                                f.model(),
                                f.actor()))
                .isEqualTo(2);
        assertThat(
                        authzJdbc.queryForObject(
                                "select definition::text from sys.attr_template_version where id=?",
                                String.class,
                                f.oldVersion()))
                .isEqualTo(oldDefinition);
    }

    @Test
    void readonlyAndForeignTargetsHaveNoWrites() throws Exception {
        var f = fixture("READ");
        long before = audits();
        mockMvc.perform(get("/api/v1/asset/models/{id}", f.model()).session(f.session()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.availableActions").isEmpty());
        action(f, "enable", "{\"version\":4,\"reason\":\"拒绝只读\"}").andExpect(status().isNotFound());
        retained(f, false, 4);
        var foreign = fixture("WRITE");
        authzJdbc.update(
                "update asset.equip_class set domain_code='D-B' where id in (select id from asset.equip_class where path like ?)",
                "/" + foreign.root() + "/%");
        action(foreign, "enable", "{\"version\":4,\"reason\":\"拒绝跨域\"}")
                .andExpect(status().isNotFound());
        assertThat(audits()).isEqualTo(before);
    }

    @Test
    void rejectsVersionStateAndUnsupportedInputWithoutMutation() throws Exception {
        var f = fixture("WRITE");
        long before = audits();
        action(f, "enable", "{\"version\":3,\"reason\":\"旧版本\"}").andExpect(status().isConflict());
        action(f, "disable", "{\"version\":4,\"reason\":\"重复状态\"}")
                .andExpect(status().isConflict());
        action(f, "enable", "{\"version\":4,\"reason\":\"\"}").andExpect(status().isBadRequest());
        action(f, "enable", "{\"version\":-1,\"reason\":\"非法版本\"}")
                .andExpect(status().isBadRequest());
        action(f, "enable", "{\"version\":4,\"reason\":\"越界字段\",\"enabled\":true}")
                .andExpect(status().isBadRequest());
        retained(f, false, 4);
        assertThat(audits()).isEqualTo(before);
    }

    @ParameterizedTest
    @ValueSource(strings = {"manufacturer", "ancestor", "domain", "specialty"})
    void stoppedReferenceBlocksEnableButAllowsDisableAndPreservesHistory(String target)
            throws Exception {
        var f = fixture("WRITE");
        switch (target) {
            case "manufacturer" ->
                    authzJdbc.update(
                            "update asset.manufacturer set enabled=false where id=?",
                            f.manufacturer());
            case "ancestor" ->
                    authzJdbc.update(
                            "update asset.equip_class set enabled=false where id=?", f.root());
            case "domain" -> {
                authzJdbc.update("update asset.asset_domain set enabled=false where code='D-A'");
                restoreDomain = true;
            }
            case "specialty" -> {
                authzJdbc.update(
                        "update sys.cfg_dict_item set enabled=false where type_code='SPECIALTY' and code='S-A'");
                restoreSpecialty = true;
            }
            default -> throw new IllegalArgumentException("受控夹具类型无效");
        }
        long before = audits();
        mockMvc.perform(get("/api/v1/asset/models/{id}", f.model()).session(f.session()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.availableActions[?(@.code == 'enable')]").isEmpty())
                .andExpect(jsonPath("$.availableActions[?(@.code == 'disable')]").isEmpty())
                .andExpect(jsonPath("$.availableActions[?(@.code == 'edit')]").isNotEmpty());
        action(f, "enable", "{\"version\":4,\"reason\":\"目录停用\"}")
                .andExpect(
                        target.equals("domain") || target.equals("specialty")
                                ? status().isUnprocessableEntity()
                                : status().isConflict());
        retained(f, false, 4);
        assertThat(audits()).isEqualTo(before);
        // 既有启用状态夹具：引用停用不级联，仍允许停用该历史型号。
        authzJdbc.update("update asset.model set enabled=true where id=?", f.model());
        action(f, "disable", "{\"version\":4,\"reason\":\"维护历史型号\"}").andExpect(status().isOk());
        retained(f, false, 5);
        assertThat(audits()).isEqualTo(before + 1);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void actualAuditFailureOrNullReceiptRollsBack(boolean nullReceipt) throws Exception {
        var f = fixture("WRITE");
        long before = audits();
        doAnswer(
                        call -> {
                            Object result = call.callRealMethod();
                            if ("asset.model.enable"
                                    .equals(((AuditCommand) call.getArgument(0)).action())) {
                                if (nullReceipt) return null;
                                throw new IllegalStateException("受控审计失败");
                            }
                            return result;
                        })
                .when(audit)
                .log(any(AuditCommand.class));
        action(f, "enable", "{\"version\":4,\"reason\":\"审计失败\"}")
                .andExpect(status().isInternalServerError());
        retained(f, false, 4);
        assertThat(audits()).isEqualTo(before);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void controlledPermissionRevocationOrIdentitySwitchAfterActualAuditRollsBack(
            boolean switchIdentity) throws Exception {
        var f = fixture("WRITE");
        long before = audits();
        doAnswer(
                        call -> {
                            Object result = call.callRealMethod();
                            if ("asset.model.enable"
                                    .equals(((AuditCommand) call.getArgument(0)).action())) {
                                if (switchIdentity) {
                                    var p =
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
                                                            p, "", p.getAuthorities()));
                                } else
                                    authzJdbc.update(
                                            "delete from sys.auth_role_permission where role_id=? and permission_code='asset:model:edit'",
                                            f.role());
                            }
                            return result;
                        })
                .when(audit)
                .log(any(AuditCommand.class));
        action(f, "enable", "{\"version\":4,\"reason\":\"末次授权\"}")
                .andExpect(status().isForbidden());
        assertThat(
                        authzJdbc.queryForObject(
                                "select enabled from asset.model where id=?",
                                Boolean.class,
                                f.model()))
                .isFalse();
        assertThat(
                        authzJdbc.queryForObject(
                                "select version from asset.model where id=?",
                                Integer.class,
                                f.model()))
                .isEqualTo(4);
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.auth_role_permission where role_id=? and permission_code='asset:model:edit'",
                                Integer.class,
                                f.role()))
                .isEqualTo(1);
        assertThat(audits()).isEqualTo(before);
    }
}
