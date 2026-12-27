package com.plant.eam.asset.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.github.kagkarlsson.scheduler.boot.config.DbSchedulerStarter;
import com.plant.eam.asset.support.ClassificationCatalogFixtures;
import com.plant.eam.audit.api.AuditApi;
import com.plant.eam.audit.api.AuditCommand;
import com.plant.eam.authz.support.AuthzScenarioSupport;
import com.plant.eam.support.DemoIntegrationTest;
import java.util.UUID;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import tools.jackson.databind.node.ObjectNode;

@DemoIntegrationTest
// Q-683：仅本类阻止调度自动启动，避免后台巡检在两次全表计数间写入审计。
@MockitoBean(types = DbSchedulerStarter.class, enforceOverride = true)
@DisplayName("AC-ASSET-012 Q-476 平台直接创建精确模板，真实IAM/HTTP与嵌入PG")
class AC_ASSET_012_ClassTemplateDirectCreationTest extends AuthzScenarioSupport {
    @org.springframework.test.context.bean.override.mockito.MockitoSpyBean(
            name = "auditHashService")
    AuditApi audit;

    record Fixture(
            UUID root, UUID middle, UUID leaf, UUID role, String code, MockHttpSession session) {}

    Fixture fixture(String access, boolean edit) throws Exception {
        var user = createDemoUsers();
        UUID role = authorRoleId(user);
        for (String p : new String[] {"sys:attr:edit", "sys:attr:view", "asset:class:view"})
            authzJdbc.update(
                    "insert into sys.auth_role_permission(role_id,permission_code) values(?,?)",
                    role,
                    p);
        if (edit)
            authzJdbc.update(
                    "insert into sys.auth_role_permission(role_id,permission_code) values(?,'asset:class:edit')",
                    role);
        authzJdbc.update(
                "insert into sys.auth_scope_rule(id,role_id,access,doc_types,org_scope,specialty_scope,specialty_codes,domain_scope,domain_codes,version) values(?,?,?,ARRAY['ASSET_CLASS']::varchar(40)[],'ALL','SPECIFIED',ARRAY[?]::varchar(32)[],'SPECIFIED',ARRAY[?]::varchar(32)[],0)",
                UUID.randomUUID(),
                role,
                access,
                "S",
                "D");
        ClassificationCatalogFixtures.enable(authzJdbc, "D", "S");
        UUID root = UUID.randomUUID(), middle = UUID.randomUUID(), leaf = UUID.randomUUID();
        String path = "/";
        UUID parent = null;
        int level = 0;
        for (UUID id : new UUID[] {root, middle, leaf}) {
            path += id + "/";
            authzJdbc.update(
                    "insert into asset.equip_class(id,parent_id,path,level,code,name,domain_code,specialty_code) values(?,?,?,?,?,'直接绑定分类','D','S')",
                    id,
                    parent,
                    path,
                    ++level,
                    id.toString());
            parent = id;
        }
        return new Fixture(
                root,
                middle,
                leaf,
                role,
                "DIRECT_" + UUID.randomUUID().toString().replace("-", ""),
                login(user.authorUsername(), user.authorPassword()));
    }

    ObjectNode body(Fixture f, String target) {
        var body = objectMapper.createObjectNode();
        body.put("code", f.code());
        body.put("name", "直接设备模板");
        body.put("targetKind", "EQUIP_CLASS");
        if (target != null) body.put("targetRef", target);
        body.set(
                "definition",
                objectMapper.readTree(
                        "{\"fields\":[{\"code\":\"x\",\"name\":\"参数\",\"type\":\"TEXT\",\"required\":false}]}"));
        return body;
    }

    org.springframework.test.web.servlet.ResultActions create(Fixture f, String target)
            throws Exception {
        return mockMvc.perform(
                post("/api/v1/attr/templates")
                        .session(f.session())
                        .with(csrf())
                        .contentType("application/json")
                        .content(body(f, target).toString()));
    }

    void noWrite(Fixture f, long audits) {
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.attr_template where code=?",
                                Long.class,
                                f.code()))
                .isZero();
        assertThat(authzJdbc.queryForObject("select count(*) from sys.aud_log", Long.class))
                .isEqualTo(audits);
    }

    @Test
    void newCodeBindingIsRejectedWithoutWriting() throws Exception {
        var f = fixture("WRITE", true);
        long audits = authzJdbc.queryForObject("select count(*) from sys.aud_log", Long.class);
        create(f, "PUMP_CENTRIFUGAL").andExpect(status().isUnprocessableEntity());
        noWrite(f, audits);
    }

    @Test
    void trustedWritableLeafAcceptsCanonicalUuidAndDraft() throws Exception {
        var f = fixture("WRITE", true);
        create(f, f.leaf().toString().toUpperCase(java.util.Locale.ROOT))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.targetRef").value(f.leaf().toString()))
                .andExpect(jsonPath("$.versions[0].status").value("DRAFT"));
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.attr_template where code=? and target_ref=?",
                                Long.class,
                                f.code(),
                                f.leaf().toString()))
                .isEqualTo(1);
    }

    @Test
    void readScopeForeignAndNonLeafCannotCreate() throws Exception {
        var read = fixture("READ", true);
        long audits = authzJdbc.queryForObject("select count(*) from sys.aud_log", Long.class);
        create(read, read.leaf().toString()).andExpect(status().isNotFound());
        noWrite(read, audits);
        var write = fixture("WRITE", true);
        audits = authzJdbc.queryForObject("select count(*) from sys.aud_log", Long.class);
        create(write, UUID.randomUUID().toString()).andExpect(status().isNotFound());
        create(write, write.middle().toString()).andExpect(status().isUnprocessableEntity());
        authzJdbc.update(
                "update asset.equip_class set domain_code='OTHER' where id in (?,?,?)",
                write.root(),
                write.middle(),
                write.leaf());
        create(write, write.leaf().toString()).andExpect(status().isNotFound());
        noWrite(write, audits);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void disabledCatalogRejectsExactCreation(boolean domain) throws Exception {
        var f = fixture("WRITE", true);
        // 独占目录，避免改变其他场景共享D/S夹具。
        String code = UUID.randomUUID().toString().replace("-", "");
        ClassificationCatalogFixtures.enable(authzJdbc, code, code);
        authzJdbc.update(
                "update sys.auth_scope_rule set domain_codes=ARRAY[?]::varchar(32)[],specialty_codes=ARRAY[?]::varchar(32)[] where role_id=?",
                code,
                code,
                f.role());
        authzJdbc.update(
                "update asset.equip_class set domain_code=?,specialty_code=? where id in (?,?,?)",
                code,
                code,
                f.root(),
                f.middle(),
                f.leaf());
        if (domain)
            authzJdbc.update("update asset.asset_domain set enabled=false where code=?", code);
        else
            authzJdbc.update(
                    "update sys.cfg_dict_item set enabled=false where type_code='SPECIALTY' and code=?",
                    code);
        long audits = authzJdbc.queryForObject("select count(*) from sys.aud_log", Long.class);
        create(f, f.leaf().toString()).andExpect(status().isUnprocessableEntity());
        noWrite(f, audits);
    }

    @Test
    void disabledAncestorRejectsExactCreation() throws Exception {
        var f = fixture("WRITE", true);
        authzJdbc.update("update asset.equip_class set enabled=false where id=?", f.root());
        long audits = authzJdbc.queryForObject("select count(*) from sys.aud_log", Long.class);
        create(f, f.leaf().toString()).andExpect(status().isConflict());
        noWrite(f, audits);
    }

    @Test
    void genericRemainsAvailableWithoutClassificationEdit() throws Exception {
        var f = fixture("WRITE", false);
        long audits = authzJdbc.queryForObject("select count(*) from sys.aud_log", Long.class);
        create(f, f.leaf().toString()).andExpect(status().isForbidden());
        noWrite(f, audits);
        create(f, null).andExpect(status().isCreated());
    }

    @Test
    void missingAuditReceiptRollsBackTemplateAndActualAudit() throws Exception {
        var f = fixture("WRITE", true);
        long audits = authzJdbc.queryForObject("select count(*) from sys.aud_log", Long.class);
        org.mockito.Mockito.doAnswer(
                        call -> {
                            var result = call.callRealMethod();
                            return "ATTR_TEMPLATE_CREATE"
                                            .equals(((AuditCommand) call.getArgument(0)).action())
                                    ? null
                                    : result;
                        })
                .when(audit)
                .log(org.mockito.ArgumentMatchers.any(AuditCommand.class));
        create(f, f.leaf().toString()).andExpect(status().isInternalServerError());
        noWrite(f, audits);
    }

    @Test
    void auditExceptionRollsBackTemplateAndActualAudit() throws Exception {
        var f = fixture("WRITE", true);
        long audits = authzJdbc.queryForObject("select count(*) from sys.aud_log", Long.class);
        org.mockito.Mockito.doAnswer(
                        call -> {
                            var result = call.callRealMethod();
                            if ("ATTR_TEMPLATE_CREATE"
                                    .equals(((AuditCommand) call.getArgument(0)).action()))
                                throw new IllegalStateException("受控审计回调失败");
                            return result;
                        })
                .when(audit)
                .log(org.mockito.ArgumentMatchers.any(AuditCommand.class));
        create(f, f.leaf().toString()).andExpect(status().isInternalServerError());
        noWrite(f, audits);
    }

    @Test
    void auditCallbackRevocationRollsBackTemplateAuditAndPermissionMutation() throws Exception {
        var f = fixture("WRITE", true);
        long audits = authzJdbc.queryForObject("select count(*) from sys.aud_log", Long.class);
        org.mockito.Mockito.doAnswer(
                        call -> {
                            var result = call.callRealMethod();
                            if ("ATTR_TEMPLATE_CREATE"
                                    .equals(((AuditCommand) call.getArgument(0)).action()))
                                authzJdbc.update(
                                        "delete from sys.auth_role_permission where role_id=? and permission_code='asset:class:edit'",
                                        f.role());
                            return result;
                        })
                .when(audit)
                .log(org.mockito.ArgumentMatchers.any(AuditCommand.class));
        create(f, f.leaf().toString()).andExpect(status().isForbidden());
        noWrite(f, audits);
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.auth_role_permission where role_id=? and permission_code='asset:class:edit'",
                                Long.class,
                                f.role()))
                .isEqualTo(1);
    }

    @Test
    void auditCallbackAttributeEditRevocationRollsBackTemplateAuditAndPermissionMutation()
            throws Exception {
        var f = fixture("WRITE", true);
        long audits = authzJdbc.queryForObject("select count(*) from sys.aud_log", Long.class);
        org.mockito.Mockito.doAnswer(
                        call -> {
                            var result = call.callRealMethod();
                            if ("ATTR_TEMPLATE_CREATE"
                                    .equals(((AuditCommand) call.getArgument(0)).action()))
                                authzJdbc.update(
                                        "delete from sys.auth_role_permission where role_id=? and permission_code='sys:attr:edit'",
                                        f.role());
                            return result;
                        })
                .when(audit)
                .log(org.mockito.ArgumentMatchers.any(AuditCommand.class));
        create(f, f.leaf().toString()).andExpect(status().isForbidden());
        noWrite(f, audits);
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.auth_role_permission where role_id=? and permission_code='sys:attr:edit'",
                                Long.class,
                                f.role()))
                .isEqualTo(1);
    }
}
