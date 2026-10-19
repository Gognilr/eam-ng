package com.plant.eam.authz.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.plant.eam.authz.api.UserScopeApi;
import com.plant.eam.authz.support.AuthzScenarioSupport;
import com.plant.eam.support.DemoIntegrationTest;
import com.plant.eam.support.DemoScenarioSupport.DemoUsers;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockHttpSession;

@DemoIntegrationTest
@DisplayName("AC-AUTHZ-006 系统管理员默认没有业务数据范围")
class AC_AUTHZ_006_SystemAdminHasNoBusinessScopeTest extends AuthzScenarioSupport {

    @Autowired private UserScopeApi userScopeApi;

    @Test
    @DisplayName("SYS_ADMIN 不能仅凭系统管理角色看到业务单据")
    void systemAdministratorGetsNoImplicitBusinessScope() throws Exception {
        DemoUsers users = createDemoUsers();
        UUID personId = personId(users.authorUserId());
        UUID postId =
                authzJdbc.queryForObject(
                        "select post_id from sys.org_person_post where person_id = ? and end_date is null",
                        UUID.class,
                        personId);
        UUID systemAdminRoleId =
                authzJdbc.queryForObject(
                        "select id from sys.auth_role where code = 'SYS_ADMIN'", UUID.class);
        LocalDate today = LocalDate.now(ZoneId.of("Asia/Shanghai"));

        authzJdbc.update("delete from sys.auth_post_role where post_id = ?", postId);
        authzJdbc.update(
                "insert into sys.auth_user_role (user_id, role_id, valid_from, reason) values (?, ?, ?, ?)",
                users.authorUserId(),
                systemAdminRoleId,
                today,
                "AC-AUTHZ-006 临时测试角色");

        var filter = userScopeApi.scopeOf(users.authorUserId(), "DEMO_REQ", false);

        assertThat(filter.grants()).isEmpty();
        assertThat(filter.includes(organizationId(users.authorUserId()))).isFalse();

        MockHttpSession admin = login(users.authorUsername(), users.authorPassword());
        mockMvc.perform(get("/api/v1/demo/requests").session(admin))
                .andExpect(status().isForbidden());
    }
}
