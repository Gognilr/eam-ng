package com.plant.eam.authz.scenario;

import static org.assertj.core.api.Assertions.assertThat;

import com.plant.eam.authz.api.UserScopeApi;
import com.plant.eam.authz.support.AuthzScenarioSupport;
import com.plant.eam.common.security.DocumentScope;
import com.plant.eam.support.DemoIntegrationTest;
import com.plant.eam.support.DemoScenarioSupport.DemoUsers;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

@DemoIntegrationTest
@DisplayName("AC-AUTHZ-002 受限账号按执行单位过滤")
class AC_AUTHZ_002_RestrictedOrganizationScopeTest extends AuthzScenarioSupport {

    @Autowired private UserScopeApi userScopeApi;

    @Test
    @DisplayName("RESTRICTED_ORG 只允许读取属于受限单位的对象")
    void restrictedOrganizationMatchesAnyRegisteredOrganizationField() {
        DemoUsers users = createDemoUsers();
        UUID restrictedOrganization = organizationId(users.authorUserId());
        authzJdbc.update(
                "update sys.iam_user set user_type = 'RESTRICTED', restricted_org_id = ? where id = ?",
                restrictedOrganization,
                users.authorUserId());
        authzJdbc.update(
                "update sys.auth_scope_rule set org_scope = 'RESTRICTED_ORG' where role_id = ?",
                authorRoleId(users));

        var filter = userScopeApi.scopeOf(users.authorUserId(), "DEMO_REQ", false);
        DocumentScope assignedToRestrictedUnit =
                new DocumentScope(
                        Set.of(UUID.randomUUID(), restrictedOrganization),
                        null,
                        null,
                        true,
                        false,
                        false);
        DocumentScope assignedElsewhere =
                new DocumentScope(Set.of(UUID.randomUUID()), null, null, true, false, false);

        assertThat(filter.includesDocument(UUID.randomUUID(), assignedToRestrictedUnit, false))
                .isTrue();
        assertThat(filter.includesDocument(UUID.randomUUID(), assignedElsewhere, false)).isFalse();
    }
}
