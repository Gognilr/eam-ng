package com.plant.eam.asset.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.plant.eam.asset.support.ClassificationCatalogFixtures;
import com.plant.eam.audit.api.AuditApi;
import com.plant.eam.audit.api.AuditCommand;
import com.plant.eam.authz.support.AuthzScenarioSupport;
import com.plant.eam.support.DemoIntegrationTest;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

@DemoIntegrationTest
@DisplayName("AC-ASSET-012 绑定审计失败回滚复制模板、索引和分类版本，嵌入PG")
class AC_ASSET_012_ClassTemplateBindingRollbackTest extends AuthzScenarioSupport {
    @MockitoSpyBean(name = "auditHashService")
    AuditApi audit;

    @Test
    void bindingAuditFailureRollsBackBothOwningModules() throws Exception {
        var user = createDemoUsers();
        ClassificationCatalogFixtures.enable(authzJdbc, "D", "S");
        UUID role = authorRoleId(user);
        for (String permission :
                new String[] {"asset:class:view", "asset:class:edit", "sys:attr:view"})
            authzJdbc.update(
                    "insert into sys.auth_role_permission(role_id,permission_code) values(?,?)",
                    role,
                    permission);
        authzJdbc.update(
                "insert into sys.auth_scope_rule(id,role_id,access,doc_types,org_scope,specialty_scope,domain_scope,version) values(?,?,'WRITE',ARRAY['ASSET_CLASS']::varchar(40)[],'ALL','ALL','ALL',0)",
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
        UUID source = UUID.randomUUID(), version = UUID.randomUUID();
        authzJdbc.update(
                "insert into sys.attr_template(id,code,name,target_kind,version) values(?,?,'源模板','EQUIP_CLASS',1)",
                source,
                source.toString());
        authzJdbc.update(
                "insert into sys.attr_template_version(id,template_id,version_no,status,definition) values(?,?,1,'PUBLISHED',cast(? as jsonb))",
                version,
                source,
                "{\"fields\":[{\"code\":\"series\",\"name\":\"系列\",\"type\":\"TEXT\"}]}");
        authzJdbc.update(
                "update sys.attr_template set current_version_id=? where id=?", version, source);
        var session = login(user.authorUsername(), user.authorPassword());
        long templates =
                authzJdbc.queryForObject("select count(*) from sys.attr_template", Long.class);
        long indexes =
                authzJdbc.queryForObject("select count(*) from sys.attr_field_index", Long.class);
        long audits = authzJdbc.queryForObject("select count(*) from sys.aud_log", Long.class);
        doAnswer(
                        call -> {
                            AuditCommand command = call.getArgument(0);
                            Object result = call.callRealMethod();
                            if ("asset.class.bind-template".equals(command.action()))
                                throw new IllegalStateException("受控绑定审计失败");
                            return result;
                        })
                .when(audit)
                .log(any());
        mockMvc.perform(
                        post("/api/v1/asset/classes/{id}/actions/bind-template", leaf)
                                .session(session)
                                .with(csrf())
                                .contentType("application/json")
                                .content(
                                        "{\"version\":0,\"sourceTemplateId\":\""
                                                + source
                                                + "\",\"sourceVersion\":1,\"reason\":\"事务回滚\"}"))
                .andExpect(status().isInternalServerError());
        assertThat(authzJdbc.queryForObject("select count(*) from sys.attr_template", Long.class))
                .isEqualTo(templates);
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.attr_field_index", Long.class))
                .isEqualTo(indexes);
        assertThat(authzJdbc.queryForObject("select count(*) from sys.aud_log", Long.class))
                .isEqualTo(audits);
        assertThat(
                        authzJdbc.queryForObject(
                                "select version from asset.equip_class where id=?",
                                Integer.class,
                                leaf))
                .isZero();
        assertThat(
                        authzJdbc.queryForObject(
                                "select target_ref is null and current_version_id=? and version=1 from sys.attr_template where id=?",
                                Boolean.class,
                                version,
                                source))
                .isTrue();
    }
}
