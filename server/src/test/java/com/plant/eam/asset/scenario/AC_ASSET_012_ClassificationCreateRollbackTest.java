package com.plant.eam.asset.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.plant.eam.audit.api.*;
import com.plant.eam.authz.support.AuthzScenarioSupport;
import com.plant.eam.support.DemoIntegrationTest;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

@DemoIntegrationTest
@DisplayName("AC-ASSET-012 分类创建与真实审计失败、空ID原子回滚，嵌入PG")
class AC_ASSET_012_ClassificationCreateRollbackTest extends AuthzScenarioSupport {
    @MockitoSpyBean(name = "auditHashService")
    AuditApi audit;

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void failedAuditRollsBackNewClassification(boolean noRecordId) throws Exception {
        var u = createDemoUsers();
        UUID role = authorRoleId(u);
        authzJdbc.update(
                "insert into sys.auth_role_permission(role_id,permission_code) values(?,'asset:class:view'),(?,'asset:class:edit')",
                role,
                role);
        authzJdbc.update(
                "insert into sys.auth_scope_rule(id,role_id,access,doc_types,org_scope,specialty_scope,domain_scope,version) values(?,?,'WRITE',ARRAY['ASSET_CLASS']::varchar(40)[],'ALL','ALL','ALL',0)",
                UUID.randomUUID(),
                role);
        var s = login(u.authorUsername(), u.authorPassword());
        long rows = authzJdbc.queryForObject("select count(*) from asset.equip_class", Long.class);
        long logs =
                authzJdbc.queryForObject(
                        "select count(*) from sys.aud_log where action='asset.class.create'",
                        Long.class);
        doAnswer(
                        call -> {
                            AuditCommand cmd = call.getArgument(0);
                            Object result = call.callRealMethod();
                            if ("asset.class.create".equals(cmd.action())) {
                                if (noRecordId) return null;
                                throw new IllegalStateException("受控审计失败");
                            }
                            return result;
                        })
                .when(audit)
                .log(any());
        mockMvc.perform(
                        post("/api/v1/asset/classes")
                                .session(s)
                                .with(csrf())
                                .contentType("application/json")
                                .content(
                                        "{\"name\":\"不得保留分类\",\"sort\":0,\"domainCode\":\"PRODUCTION\",\"specialtyCode\":\"MECH\"}"))
                .andExpect(status().isInternalServerError());
        assertThat(authzJdbc.queryForObject("select count(*) from asset.equip_class", Long.class))
                .isEqualTo(rows);
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.aud_log where action='asset.class.create'",
                                Long.class))
                .isEqualTo(logs);
    }
}
