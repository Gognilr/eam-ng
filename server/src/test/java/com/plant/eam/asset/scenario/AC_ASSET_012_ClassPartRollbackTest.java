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
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

@DemoIntegrationTest
@DisplayName("AC-ASSET-012 部位写入与真实审计事务回滚，嵌入PG")
class AC_ASSET_012_ClassPartRollbackTest extends AuthzScenarioSupport {
    @MockitoSpyBean(name = "auditHashService")
    AuditApi audit;

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void auditFailureAfterActualInsertRollsBackPartAndAudit(boolean noRecordId) throws Exception {
        var user = createDemoUsers();
        ClassificationCatalogFixtures.enable(authzJdbc, "D", "S");
        UUID role = authorRoleId(user);
        UUID id = UUID.randomUUID();
        authzJdbc.update(
                "insert into sys.auth_role_permission(role_id,permission_code) values(?,'asset:class:view'),(?,'asset:class:edit')",
                role,
                role);
        authzJdbc.update(
                "insert into sys.auth_scope_rule(id,role_id,access,doc_types,org_scope,specialty_scope,domain_scope,version) values(?,?,'WRITE',ARRAY['ASSET_CLASS']::varchar(40)[],'ALL','ALL','ALL',0)",
                UUID.randomUUID(),
                role);
        UUID root = UUID.randomUUID(), middle = UUID.randomUUID();
        authzJdbc.update(
                "insert into asset.equip_class(id,parent_id,path,level,code,name,domain_code,specialty_code) values(?,null,?,1,?,'回滚专业','D','S'),(?,?,?,2,?,'回滚大类','D','S'),(?,?,?,3,?,'回滚子类','D','S')",
                root,
                "/" + root + "/",
                root.toString(),
                middle,
                root,
                "/" + root + "/" + middle + "/",
                middle.toString(),
                id,
                middle,
                "/" + root + "/" + middle + "/" + id + "/",
                id.toString());
        var session = login(user.authorUsername(), user.authorPassword());
        long before =
                authzJdbc.queryForObject(
                        "select count(*) from sys.aud_log where action='asset.class-part.create'",
                        Long.class);
        doAnswer(
                        call -> {
                            AuditCommand cmd = call.getArgument(0);
                            Object result = call.callRealMethod();
                            if ("asset.class-part.create".equals(cmd.action())) {
                                if (noRecordId) return null;
                                throw new IllegalStateException("受控审计失败");
                            }
                            return result;
                        })
                .when(audit)
                .log(any());
        mockMvc.perform(
                        post("/api/v1/asset/classes/{id}/parts", id)
                                .session(session)
                                .with(csrf())
                                .contentType("application/json")
                                .content("{\"code\":\"P\",\"name\":\"部位\",\"sort\":0}"))
                .andExpect(status().isInternalServerError());
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from asset.class_part where class_id=?",
                                Integer.class,
                                id))
                .isZero();
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.aud_log where action='asset.class-part.create'",
                                Long.class))
                .isEqualTo(before);
    }
}
