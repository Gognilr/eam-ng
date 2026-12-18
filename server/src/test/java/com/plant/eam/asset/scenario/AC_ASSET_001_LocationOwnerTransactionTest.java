package com.plant.eam.asset.scenario;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.plant.eam.asset.app.LocationCommandFacade;
import com.plant.eam.asset.app.LocationMaintenanceService;
import com.plant.eam.asset.app.LocationOwnerService;
import com.plant.eam.asset.app.LocationQueryService;
import com.plant.eam.audit.api.AuditApi;
import com.plant.eam.authz.api.PermissionApi;
import com.plant.eam.authz.api.UserScopeApi;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.ScopeFilter;
import com.plant.eam.common.security.UserPrincipal;
import com.plant.eam.org.api.OrgQueryApi;
import com.plant.eam.org.api.OrgUnitRef;
import com.plant.eam.support.DemoIntegrationTest;
import com.plant.eam.support.DemoScenarioSupport;
import java.time.Clock;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** 嵌入PG真实位置事务；身份/授权/组织/审计API受控，不计真实业务联调或完整AC。 */
@DemoIntegrationTest
@Transactional
@Import(AC_ASSET_001_LocationOwnerTransactionTest.ControlledConfiguration.class)
@DisplayName("AC-ASSET-001 属地事务及受控授权边界")
class AC_ASSET_001_LocationOwnerTransactionTest extends DemoScenarioSupport {
    @Autowired
    @Qualifier("controlledLocationOwnerService")
    LocationOwnerService service;

    @Autowired ControlledPorts ports;

    @Autowired
    @Qualifier("controlledLocationCommandFacade")
    LocationCommandFacade commands;

    PermissionApi permissions;
    UserScopeApi scopes;
    OrgQueryApi organizations;
    AuditApi audit;
    UUID user;
    UUID oldOwner;
    UUID newOwner;
    UUID root;
    UUID child;

    @BeforeEach
    void prepare() {
        permissions = ports.permissions();
        scopes = ports.scopes();
        organizations = ports.organizations();
        audit = ports.audit();
        reset(permissions, scopes, organizations, audit);
        var fixture = createDemoUsers();
        user = fixture.authorUserId();
        oldOwner = fixture.authorOrgId();
        newOwner = createDemoUsers().authorOrgId();
        var principal = new UserPrincipal(user, null, oldOwner, "受控测试用户", false, List.of());
        SecurityContextHolder.getContext()
                .setAuthentication(
                        new UsernamePasswordAuthenticationToken(
                                principal, null, principal.getAuthorities()));
        when(permissions.has(user, "asset:location:owner")).thenReturn(true);
        when(scopes.scopeOf(user, "ASSET_LOCATION", true))
                .thenReturn(new ScopeFilter(user, "ASSET_LOCATION", Set.of(), true));
        when(organizations.unit(newOwner))
                .thenReturn(
                        new OrgUnitRef(
                                newOwner,
                                null,
                                "/" + newOwner + "/",
                                1,
                                "TEST",
                                "测试组织",
                                "TEST",
                                "ACTIVE",
                                0,
                                Set.of()));
        root = insert(null, oldOwner, oldOwner);
        child = insert(root, null, oldOwner);
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    UUID insert(UUID parent, UUID explicit, UUID effective) {
        UUID id = UUID.randomUUID();
        String path = parent == null ? "/" + id + "/" : "/" + parent + "/" + id + "/";
        jdbcTemplate.update(
                "insert into asset.location(id,parent_id,path,depth,node_type,code,name,owner_org_id,effective_owner_org_id) values(?,?,?,?,'AREA',?,'测试位置',?,?)",
                id,
                parent,
                path,
                parent == null ? 1 : 2,
                id.toString().substring(0, 20),
                explicit,
                effective);
        return id;
    }

    @Test
    void changesInheritedOwnerButPreservesOverrideAndAppendsHistory() {
        UUID override = insert(root, oldOwner, oldOwner);
        long seq =
                jdbcTemplate.queryForObject(
                        "select sync_seq from asset.location where id=?", Long.class, child);
        assertThat(service.setOwner(root, 0, newOwner, "属地调整")).isEqualTo(1);
        assertThat(owner(child)).isEqualTo(newOwner);
        assertThat(owner(override)).isEqualTo(oldOwner);
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select version from asset.location where id=?",
                                Integer.class,
                                child))
                .isEqualTo(1);
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select sync_seq from asset.location where id=?",
                                Long.class,
                                child))
                .isGreaterThan(seq);
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select changed_by from asset.location_owner_hist where location_id=?",
                                UUID.class,
                                root))
                .isEqualTo(user);
        verify(audit)
                .log(
                        argThat(
                                command ->
                                        root.equals(command.docId())
                                                && user.equals(command.operatorId())));
    }

    @Test
    void rejectsProposedOwnerOutsideWriteScopeWithoutWrites() {
        when(scopes.scopeOf(user, "ASSET_LOCATION", true))
                .thenReturn(new ScopeFilter(user, "ASSET_LOCATION", Set.of(oldOwner), false));
        assertCode("COMMON-404", () -> service.setOwner(root, 0, newOwner, "调整"));
        unchanged();
    }

    @Test
    void rejectsHiddenDescendantAndStaleVersion() {
        UUID hidden = insert(root, newOwner, newOwner);
        when(scopes.scopeOf(user, "ASSET_LOCATION", true))
                .thenReturn(new ScopeFilter(user, "ASSET_LOCATION", Set.of(oldOwner), false));
        assertCode("COMMON-404", () -> service.setOwner(root, 0, oldOwner, "调整"));
        assertThat(owner(hidden)).isEqualTo(newOwner);
        when(scopes.scopeOf(user, "ASSET_LOCATION", true))
                .thenReturn(new ScopeFilter(user, "ASSET_LOCATION", Set.of(), true));
        assertCode("COMMON-409-VERSION", () -> service.setOwner(root, 7, newOwner, "调整"));
        unchanged();
    }

    @Test
    void rejectsRevocationAtFinalAdmission() {
        when(permissions.has(user, "asset:location:owner")).thenReturn(true, true, false);
        assertCode("COMMON-403", () -> service.setOwner(root, 0, newOwner, "调整"));
        unchanged();
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void rollsBackLocationAndHistoryWhenAuditFails() {
        // 本用例夹具在一次性嵌入PG提交；实际Spring事务代理回滚服务全部写入。
        when(audit.log(any())).thenThrow(new IllegalStateException("受控审计失败"));
        assertThatThrownBy(() -> service.setOwner(root, 0, newOwner, "调整"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("受控审计失败");
        assertThat(owner(root)).isEqualTo(oldOwner);
        assertThat(owner(child)).isEqualTo(oldOwner);
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select version from asset.location where id=?",
                                Integer.class,
                                root))
                .isZero();
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select count(*) from asset.location_owner_hist where location_id=?",
                                Long.class,
                                root))
                .isZero();
        verify(audit).log(any());
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void rollsBackWholeCommandWhenRealReadBackPermissionRejects() {
        // 控制写API允许，实际query使用真实authz拒绝该夹具未获授权的view。
        assertCode("COMMON-403", () -> commands.setOwner(root, 0, newOwner, "读回失败必须回滚"));
        assertThat(owner(root)).isEqualTo(oldOwner);
        assertThat(owner(child)).isEqualTo(oldOwner);
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select count(*) from asset.location_owner_hist where location_id=?",
                                Long.class,
                                root))
                .isZero();
        verify(audit).log(any());
    }

    @Test
    void rejectsInactiveOrganizationAndInvalidReasonAndKeepsNoOpQuiet() {
        assertCode("COMMON-400", () -> service.setOwner(root, 0, newOwner, " "));
        when(organizations.unit(newOwner)).thenReturn(null);
        assertCode("COMMON-422", () -> service.setOwner(root, 0, newOwner, "调整"));
        assertThat(service.setOwner(root, 0, oldOwner, "保持属地")).isZero();
        unchanged();
    }

    @Test
    void rejectsMissingIdentityAndMismatchedScopeProvider() {
        SecurityContextHolder.clearContext();
        assertCode("COMMON-401", () -> service.setOwner(root, 0, newOwner, "调整"));
        var principal = new UserPrincipal(user, null, oldOwner, "受控测试用户", false, List.of());
        SecurityContextHolder.getContext()
                .setAuthentication(
                        new UsernamePasswordAuthenticationToken(
                                principal, null, principal.getAuthorities()));
        when(scopes.scopeOf(user, "ASSET_LOCATION", true))
                .thenReturn(new ScopeFilter(UUID.randomUUID(), "ASSET_LOCATION", Set.of(), true));
        assertCode("COMMON-403", () -> service.setOwner(root, 0, newOwner, "调整"));
        unchanged();
    }

    UUID owner(UUID id) {
        return jdbcTemplate.queryForObject(
                "select effective_owner_org_id from asset.location where id=?", UUID.class, id);
    }

    void unchanged() {
        assertThat(owner(root)).isEqualTo(oldOwner);
        assertThat(owner(child)).isEqualTo(oldOwner);
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select count(*) from asset.location_owner_hist where location_id=?",
                                Long.class,
                                root))
                .isZero();
        verifyNoInteractions(audit);
    }

    void assertCode(String code, Runnable call) {
        assertThatThrownBy(call::run)
                .isInstanceOf(BizException.class)
                .satisfies(error -> assertThat(((BizException) error).code()).isEqualTo(code));
    }

    record ControlledPorts(
            PermissionApi permissions,
            UserScopeApi scopes,
            OrgQueryApi organizations,
            AuditApi audit) {}

    @TestConfiguration(proxyBeanMethods = false)
    static class ControlledConfiguration {
        // 只供本夹具显式注入；T04和正常控制器继续装配生产Facade。
        @Bean(defaultCandidate = false)
        LocationCommandFacade controlledLocationCommandFacade(
                @Qualifier("controlledLocationOwnerService") LocationOwnerService owner,
                LocationMaintenanceService maintenance,
                LocationQueryService query) {
            return new LocationCommandFacade(owner, maintenance, query);
        }

        @Bean
        ControlledPorts controlledPorts() {
            return new ControlledPorts(
                    mock(PermissionApi.class),
                    mock(UserScopeApi.class),
                    mock(OrgQueryApi.class),
                    mock(AuditApi.class));
        }

        @Bean(defaultCandidate = false)
        LocationOwnerService controlledLocationOwnerService(
                JdbcTemplate jdbc,
                ControlledPorts ports,
                ApplicationEventPublisher events,
                com.plant.eam.org.api.OrgUnitReferenceApi references,
                Clock clock) {
            return new LocationOwnerService(
                    jdbc,
                    ports.permissions(),
                    ports.scopes(),
                    ports.organizations(),
                    references,
                    ports.audit(),
                    events,
                    clock);
        }
    }
}
