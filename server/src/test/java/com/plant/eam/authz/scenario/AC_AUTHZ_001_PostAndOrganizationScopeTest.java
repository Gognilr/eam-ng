package com.plant.eam.authz.scenario;

import static org.assertj.core.api.Assertions.assertThat;

import com.plant.eam.authz.api.UserScopeApi;
import com.plant.eam.authz.support.AuthzScenarioSupport;
import com.plant.eam.org.api.OrgAccessDataChanged;
import com.plant.eam.support.DemoIntegrationTest;
import com.plant.eam.support.DemoScenarioSupport.DemoUsers;
import java.time.Clock;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;

@DemoIntegrationTest
@DisplayName("AC-AUTHZ-001 岗位组织变更立即刷新数据范围")
class AC_AUTHZ_001_PostAndOrganizationScopeTest extends AuthzScenarioSupport {

    @Autowired private UserScopeApi userScopeApi;
    @Autowired private ApplicationEventPublisher eventPublisher;
    @Autowired private Clock clock;

    @Test
    @DisplayName("人员调岗后只保留新岗位组织的工单范围")
    void scopeChangesWhenCurrentPostChangesOrganization() {
        DemoUsers users = createDemoUsers();
        UUID roleId = authorRoleId(users);
        UUID personId = personId(users.authorUserId());
        UUID oldOrganization = organizationId(users.authorUserId());
        UUID newOrganization = UUID.randomUUID();
        String suffix =
                users.authorUsername().substring(users.authorUsername().lastIndexOf('-') + 1);
        UUID newPostId = UUID.randomUUID();
        OffsetDateTime now = OffsetDateTime.now(clock);
        LocalDate today = LocalDate.ofInstant(clock.instant(), ZoneId.of("Asia/Shanghai"));

        authzJdbc.update(
                "update sys.auth_scope_rule set org_scope = 'POST_ORG_TREE' where role_id = ?",
                roleId);
        var before = userScopeApi.scopeOf(users.authorUserId(), "DEMO_REQ", true);
        assertThat(before.includes(oldOrganization)).isTrue();
        assertThat(before.includes(newOrganization)).isFalse();

        authzJdbc.update(
                "insert into sys.org_unit (id, parent_id, path, depth, code, name, type_code, sort, status, created_at, updated_at, version) values (?, null, ?, 1, ?, ?, (select code from sys.org_type order by code limit 1), 0, 'ACTIVE', ?, ?, 0)",
                newOrganization,
                "/" + newOrganization + "/",
                "NEXT_" + suffix,
                "NEXT_" + suffix,
                now,
                now);
        authzJdbc.update(
                "insert into sys.org_post (id, code, name, org_unit_id, sort, enabled, created_at, updated_at, version) values (?, ?, ?, ?, 0, true, ?, ?, 0)",
                newPostId,
                "POST_NEXT_" + suffix,
                "调岗后岗位",
                newOrganization,
                now,
                now);
        authzJdbc.update(
                "update sys.org_person_post set end_date = ? where person_id = ? and end_date is null",
                today.minusDays(1),
                personId);
        authzJdbc.update(
                "insert into sys.org_person_post (person_id, post_id, primary_post, start_date) values (?, ?, true, ?)",
                personId,
                newPostId,
                today);
        authzJdbc.update(
                "insert into sys.auth_post_role (post_id, role_id) values (?, ?)",
                newPostId,
                roleId);

        eventPublisher.publishEvent(new OrgAccessDataChanged(personId, OffsetDateTime.now(clock)));

        var after = userScopeApi.scopeOf(users.authorUserId(), "DEMO_REQ", true);
        assertThat(after.includes(newOrganization)).isTrue();
        assertThat(after.includes(oldOrganization)).isFalse();
    }
}
