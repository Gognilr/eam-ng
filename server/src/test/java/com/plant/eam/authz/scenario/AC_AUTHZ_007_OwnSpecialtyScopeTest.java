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
@DisplayName("AC-AUTHZ-007 专业范围按本人负责专业过滤")
class AC_AUTHZ_007_OwnSpecialtyScopeTest extends AuthzScenarioSupport {

    @Autowired private UserScopeApi userScopeApi;

    @Test
    @DisplayName("OWN 专业范围只包含 org_person.specialty_codes")
    void ownSpecialtyScopeDoesNotIncludeOtherSpecialties() {
        DemoUsers users = createDemoUsers();
        UUID roleId = authorRoleId(users);
        authzJdbc.update(
                "update sys.org_person set specialty_codes = array['ELECTRICAL']::varchar[] where id = ?",
                personId(users.authorUserId()));
        authzJdbc.update(
                "update sys.auth_scope_rule set specialty_scope = 'OWN' where role_id = ?", roleId);

        var filter = userScopeApi.scopeOf(users.authorUserId(), "DEMO_REQ", false);
        var electrical =
                new DocumentScope(
                        Set.of(organizationId(users.authorUserId())),
                        "ELECTRICAL",
                        null,
                        true,
                        true,
                        false);
        var mechanical =
                new DocumentScope(
                        Set.of(organizationId(users.authorUserId())),
                        "MECHANICAL",
                        null,
                        true,
                        true,
                        false);

        assertThat(filter.includesDocument(UUID.randomUUID(), electrical, false)).isTrue();
        assertThat(filter.includesDocument(UUID.randomUUID(), mechanical, false)).isFalse();
        assertThat(filter.grants())
                .anySatisfy(grant -> assertThat(grant.specialtyCodes()).contains("ELECTRICAL"));
    }

    @Test
    @DisplayName("多条规则保留组织与专业的对应关系，不形成交叉授权")
    void separateRulesDoNotCreateCrossProductGrants() {
        DemoUsers firstOrganization = createDemoUsers();
        DemoUsers secondOrganization = createDemoUsers();
        UUID roleId = authorRoleId(firstOrganization);
        UUID electricalOrganization = organizationId(firstOrganization.authorUserId());
        UUID mechanicalOrganization = organizationId(secondOrganization.authorUserId());

        authzJdbc.update(
                "update sys.auth_scope_rule set org_scope = 'SPECIFIED', org_ids = array[?]::uuid[], specialty_scope = 'SPECIFIED', specialty_codes = array['ELECTRICAL']::varchar[] where role_id = ?",
                electricalOrganization,
                roleId);
        authzJdbc.update(
                "insert into sys.auth_scope_rule (role_id, access, doc_types, org_scope, org_ids, specialty_scope, specialty_codes, domain_scope, domain_codes) values (?, 'WRITE', array['DEMO_REQ']::varchar(40)[], 'SPECIFIED', array[?]::uuid[], 'SPECIFIED', array['MECHANICAL']::varchar[], 'ALL', null)",
                roleId,
                mechanicalOrganization);

        var filter = userScopeApi.scopeOf(firstOrganization.authorUserId(), "DEMO_REQ", false);
        var electrical =
                new DocumentScope(
                        Set.of(electricalOrganization), "ELECTRICAL", null, true, true, false);
        var mechanical =
                new DocumentScope(
                        Set.of(mechanicalOrganization), "MECHANICAL", null, true, true, false);
        var crossOrganizationMechanical =
                new DocumentScope(
                        Set.of(electricalOrganization), "MECHANICAL", null, true, true, false);
        var crossOrganizationElectrical =
                new DocumentScope(
                        Set.of(mechanicalOrganization), "ELECTRICAL", null, true, true, false);

        assertThat(filter.includesDocument(UUID.randomUUID(), electrical, false)).isTrue();
        assertThat(filter.includesDocument(UUID.randomUUID(), mechanical, false)).isTrue();
        assertThat(filter.includesDocument(UUID.randomUUID(), crossOrganizationMechanical, false))
                .isFalse();
        assertThat(filter.includesDocument(UUID.randomUUID(), crossOrganizationElectrical, false))
                .isFalse();
    }
}
