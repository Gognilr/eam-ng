package com.plant.eam.asset.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.plant.eam.audit.api.AuditApi;
import com.plant.eam.audit.api.AuditCommand;
import com.plant.eam.authz.support.AuthzScenarioSupport;
import com.plant.eam.common.security.UserPrincipal;
import com.plant.eam.support.DemoIntegrationTest;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

@DemoIntegrationTest
@DisplayName("AC-ASSET-012 制造商创建修改启停与真实审计原子回滚，嵌入PG")
class AC_ASSET_012_ManufacturerRollbackTest extends AuthzScenarioSupport {
    @MockitoSpyBean(name = "auditHashService")
    AuditApi audit;

    @ParameterizedTest
    @CsvSource({
        "create,false",
        "create,true",
        "update,false",
        "update,true",
        "disable,false",
        "disable,true",
        "enable,false",
        "enable,true"
    })
    void actualAuditFailureRollsBackEntireMutation(String operation, boolean noRecordId)
            throws Exception {
        var user = createDemoUsers();
        UUID role = authorRoleId(user), id = UUID.randomUUID();
        authzJdbc.update(
                "insert into sys.auth_role_permission(role_id,permission_code) values(?,'asset:model:edit')",
                role);
        authzJdbc.update("insert into asset.manufacturer(id,name) values(?,?)", id, "原制造商" + id);
        if ("enable".equals(operation))
            authzJdbc.update("update asset.manufacturer set enabled=false where id=?", id);
        var session = login(user.authorUsername(), user.authorPassword());
        var before = authzJdbc.queryForMap("select * from asset.manufacturer where id=?", id);
        long count =
                authzJdbc.queryForObject("select count(*) from asset.manufacturer", Long.class);
        long logs =
                authzJdbc.queryForObject(
                        "select count(*) from sys.aud_log where action like 'asset.manufacturer.%'",
                        Long.class);
        doAnswer(
                        call -> {
                            AuditCommand command = call.getArgument(0);
                            var result = call.callRealMethod();
                            if (command.action().equals("asset.manufacturer." + operation)) {
                                if (noRecordId) return null;
                                throw new IllegalStateException("受控真实审计失败");
                            }
                            return result;
                        })
                .when(audit)
                .log(any());
        String url = "/api/v1/asset/manufacturers";
        var request =
                switch (operation) {
                    case "create" -> post(url).content("{\"name\":\"不得保留" + id + "\"}");
                    case "update" ->
                            put(url + "/" + id)
                                    .content("{\"version\":0,\"name\":\"不得保留" + id + "\"}");
                    default ->
                            post(url + "/" + id + "/actions/" + operation)
                                    .content("{\"version\":0,\"reason\":\"受控停用\"}");
                };
        mockMvc.perform(request.session(session).with(csrf()).contentType("application/json"))
                .andExpect(status().isInternalServerError());
        assertThat(authzJdbc.queryForMap("select * from asset.manufacturer where id=?", id))
                .isEqualTo(before);
        assertThat(authzJdbc.queryForObject("select count(*) from asset.manufacturer", Long.class))
                .isEqualTo(count);
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.aud_log where action like 'asset.manufacturer.%'",
                                Long.class))
                .isEqualTo(logs);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void realAuditCallbackRevokesPermissionOrSwitchesIdentityAndRollsBack(boolean switchesIdentity)
            throws Exception {
        var user = createDemoUsers();
        UUID role = authorRoleId(user), id = UUID.randomUUID();
        authzJdbc.update(
                "insert into sys.auth_role_permission(role_id,permission_code) values(?,'asset:model:edit')",
                role);
        authzJdbc.update("insert into asset.manufacturer(id,name) values(?,?)", id, "边界制造商" + id);
        var session = login(user.authorUsername(), user.authorPassword());
        var before = authzJdbc.queryForMap("select * from asset.manufacturer where id=?", id);
        long logs =
                authzJdbc.queryForObject(
                        "select count(*) from sys.aud_log where action='asset.manufacturer.disable'",
                        Long.class);
        doAnswer(
                        call -> {
                            AuditCommand command = call.getArgument(0);
                            var result = call.callRealMethod();
                            if ("asset.manufacturer.disable".equals(command.action())) {
                                if (switchesIdentity) {
                                    var principal =
                                            new UserPrincipal(
                                                    UUID.randomUUID(),
                                                    null,
                                                    null,
                                                    "受控身份切换",
                                                    false,
                                                    List.of("asset:model:edit"));
                                    SecurityContextHolder.getContext()
                                            .setAuthentication(
                                                    new UsernamePasswordAuthenticationToken(
                                                            principal,
                                                            "",
                                                            principal.getAuthorities()));
                                } else
                                    authzJdbc.update(
                                            "delete from sys.auth_role_permission where role_id=? and permission_code='asset:model:edit'",
                                            role);
                            }
                            return result;
                        })
                .when(audit)
                .log(any());
        mockMvc.perform(
                        post("/api/v1/asset/manufacturers/{id}/actions/disable", id)
                                .session(session)
                                .with(csrf())
                                .contentType("application/json")
                                .content("{\"version\":0,\"reason\":\"受控回调边界\"}"))
                .andExpect(status().isForbidden());
        assertThat(authzJdbc.queryForMap("select * from asset.manufacturer where id=?", id))
                .isEqualTo(before);
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.aud_log where action='asset.manufacturer.disable'",
                                Long.class))
                .isEqualTo(logs);
    }
}
