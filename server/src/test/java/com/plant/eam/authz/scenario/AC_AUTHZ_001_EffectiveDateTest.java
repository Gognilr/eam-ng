package com.plant.eam.authz.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

import com.plant.eam.authz.app.ScopeTestSupport;
import com.plant.eam.org.api.OrgQueryApi;
import com.plant.eam.support.*;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;

@DemoIntegrationTest
@DisplayName("AC-AUTHZ-001 任职和临时角色跨日失效")
class AC_AUTHZ_001_EffectiveDateTest extends ScopeTestSupport {

    @Autowired org.springframework.transaction.PlatformTransactionManager transactions;

    @org.junit.jupiter.api.Test
    void concurrentRevocationBeforeCommitDiscardsTheWrite() {
        var u = createDemoUsers();
        var who = u.authorUserId();
        var organization = mock(OrgQueryApi.class);
        UUID post =
                jdbcTemplate.queryForObject(
                        "select post_id from sys.org_person_post where person_id=(select person_id from sys.iam_user where id=?)",
                        UUID.class,
                        who);
        when(organization.currentPostIds(any())).thenReturn(List.of(post));
        var hot = scopeService(organization, clock);
        jdbcTemplate.execute("create table scope_effect (actor uuid primary key)");
        var tx = new org.springframework.transaction.support.TransactionTemplate(transactions);
        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () ->
                                tx.executeWithoutResult(
                                        ignored -> {
                                            assertThat(
                                                            hot.scopeOf(who, "DEMO_REQ", true)
                                                                    .includes(u.authorOrgId()))
                                                    .isTrue();
                                            jdbcTemplate.update(
                                                    "insert into scope_effect(actor) values (?)",
                                                    who);
                                            java.util.concurrent.CompletableFuture.runAsync(
                                                            () -> {
                                                                when(organization.currentPostIds(
                                                                                any()))
                                                                        .thenReturn(List.of());
                                                                jdbcTemplate.update(
                                                                        "update sys.auth_version set version=version+1 where id=1");
                                                            })
                                                    .orTimeout(
                                                            10,
                                                            java.util.concurrent.TimeUnit.SECONDS)
                                                    .join();
                                        }))
                .isInstanceOf(com.plant.eam.common.api.BizException.class);
        assertThat(jdbcTemplate.queryForObject("select count(*) from scope_effect", Integer.class))
                .isZero();
        assertThat(hot.scopeOf(who, "DEMO_REQ", true).includes(u.authorOrgId())).isFalse();
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void expiry(boolean temporary) {
        var u = createDemoUsers();
        var who = u.authorUserId();
        Clock c = mock(Clock.class);
        var organization = mock(OrgQueryApi.class);
        var end = Instant.parse("2026-12-24T15:59:59Z");
        when(c.instant()).thenReturn(end);
        UUID post =
                jdbcTemplate.queryForObject(
                        "select post_id from sys.org_person_post where person_id=(select person_id from sys.iam_user where id=?)",
                        UUID.class,
                        who);
        if (temporary)
            jdbcTemplate.update(
                    "insert into sys.auth_user_role(user_id,role_id,valid_from,valid_to,reason) select ?,role_id,date '2026-12-23',date '2026-12-24','test' from sys.auth_post_role where post_id=?",
                    who,
                    post);
        else when(organization.currentPostIds(any())).thenReturn(List.of(post));
        var hot = scopeService(organization, c);
        assertThat(hot.scopeOf(who, "DEMO_REQ", true).includes(u.authorOrgId())).isTrue();
        assertThat(hot.scopeOf(who, "DEMO_REQ", false).includes(u.authorOrgId())).isTrue();
        when(c.instant()).thenReturn(end.plusSeconds(1));
        when(organization.currentPostIds(any())).thenReturn(List.of());
        assertThat(hot.scopeOf(who, "DEMO_REQ", false).includes(u.authorOrgId())).isFalse();
        var fresh = scopeService(organization, c);
        assertThat(fresh.scopeOf(who, "DEMO_REQ", true).includes(u.authorOrgId())).isFalse();
        assertThat(hot.scopeOf(who, "DEMO_REQ", true).includes(u.authorOrgId()))
                .as("same scope after midnight")
                .isFalse();
    }
}
