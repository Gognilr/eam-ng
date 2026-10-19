package com.plant.eam.asset.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.plant.eam.audit.api.AuditApi;
import com.plant.eam.audit.api.AuditCommand;
import com.plant.eam.authz.support.AuthzScenarioSupport;
import com.plant.eam.support.DemoIntegrationTest;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

@DemoIntegrationTest
@DisplayName("AC-ASSET-012 分类名称排序与真实审计原子回滚，嵌入PG")
class AC_ASSET_012_ClassificationRollbackTest extends AuthzScenarioSupport {
    @MockitoSpyBean(name = "auditHashService")
    AuditApi audit;

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void failedAuditRollsBackClassMetadataVersionAndAudit(boolean noRecordId) throws Exception {
        var user = createDemoUsers();
        UUID role = authorRoleId(user), id = UUID.randomUUID();
        authzJdbc.update(
                "insert into sys.auth_role_permission(role_id,permission_code) values(?,'asset:class:view'),(?,'asset:class:edit')",
                role,
                role);
        authzJdbc.update(
                "insert into sys.auth_scope_rule(id,role_id,access,doc_types,org_scope,specialty_scope,domain_scope,version) values(?,?,'WRITE',ARRAY['ASSET_CLASS']::varchar(40)[],'ALL','ALL','ALL',0)",
                UUID.randomUUID(),
                role);
        authzJdbc.update(
                "insert into asset.equip_class(id,path,level,code,name,domain_code,specialty_code,sort) values(?,?,1,?,'原名称','D','S',2)",
                id,
                "/" + id + "/",
                id.toString());
        var session = login(user.authorUsername(), user.authorPassword());
        var before =
                authzJdbc.queryForMap(
                        "select name,sort,version,updated_at,updated_by from asset.equip_class where id=?",
                        id);
        long auditBefore =
                authzJdbc.queryForObject(
                        "select count(*) from sys.aud_log where action='asset.class.update'",
                        Long.class);
        doAnswer(
                        call -> {
                            AuditCommand cmd = call.getArgument(0);
                            Object result = call.callRealMethod();
                            if ("asset.class.update".equals(cmd.action())) {
                                if (noRecordId) return null;
                                throw new IllegalStateException("受控审计失败");
                            }
                            return result;
                        })
                .when(audit)
                .log(any());
        mockMvc.perform(
                        put("/api/v1/asset/classes/{id}", id)
                                .session(session)
                                .with(csrf())
                                .contentType("application/json")
                                .content("{\"version\":0,\"name\":\"禁止保留\",\"sort\":7}"))
                .andExpect(status().isInternalServerError());
        assertThat(
                        authzJdbc.queryForMap(
                                "select name,sort,version,updated_at,updated_by from asset.equip_class where id=?",
                                id))
                .isEqualTo(before);
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.aud_log where action='asset.class.update'",
                                Long.class))
                .isEqualTo(auditBefore);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void failedAuditRollsBackClassificationStatusAndAudit(boolean noRecordId) throws Exception {
        var user = createDemoUsers();
        UUID role = authorRoleId(user), id = UUID.randomUUID();
        authzJdbc.update(
                "insert into sys.auth_role_permission(role_id,permission_code) values(?,'asset:class:view'),(?,'asset:class:edit')",
                role,
                role);
        authzJdbc.update(
                "insert into sys.auth_scope_rule(id,role_id,access,doc_types,org_scope,specialty_scope,domain_scope,version) values(?,?,'WRITE',ARRAY['ASSET_CLASS']::varchar(40)[],'ALL','ALL','ALL',0)",
                UUID.randomUUID(),
                role);
        authzJdbc.update(
                "insert into asset.equip_class(id,path,level,code,name,domain_code,specialty_code,sort) values(?,?,1,?,'原名称','D','S',2)",
                id,
                "/" + id + "/",
                id.toString());
        var session = login(user.authorUsername(), user.authorPassword());
        var before =
                authzJdbc.queryForMap(
                        "select enabled,version,updated_at,updated_by from asset.equip_class where id=?",
                        id);
        long auditBefore =
                authzJdbc.queryForObject(
                        "select count(*) from sys.aud_log where action='asset.class.disable'",
                        Long.class);
        doAnswer(
                        call -> {
                            AuditCommand cmd = call.getArgument(0);
                            Object result = call.callRealMethod();
                            if ("asset.class.disable".equals(cmd.action())) {
                                if (noRecordId) return null;
                                throw new IllegalStateException("受控审计失败");
                            }
                            return result;
                        })
                .when(audit)
                .log(any());
        mockMvc.perform(
                        post("/api/v1/asset/classes/{id}/actions/disable", id)
                                .session(session)
                                .with(csrf())
                                .contentType("application/json")
                                .content("{\"version\":0,\"reason\":\"受控停用\"}"))
                .andExpect(status().isInternalServerError());
        assertThat(
                        authzJdbc.queryForMap(
                                "select enabled,version,updated_at,updated_by from asset.equip_class where id=?",
                                id))
                .isEqualTo(before);
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.aud_log where action='asset.class.disable'",
                                Long.class))
                .isEqualTo(auditBefore);
    }
}
