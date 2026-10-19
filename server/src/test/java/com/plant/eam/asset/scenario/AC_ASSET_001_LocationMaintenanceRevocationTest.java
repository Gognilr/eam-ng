package com.plant.eam.asset.scenario;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.plant.eam.asset.api.LocationCreateRequest;
import com.plant.eam.asset.app.LocationMaintenanceService;
import com.plant.eam.audit.api.AuditApi;
import com.plant.eam.authz.api.PermissionApi;
import com.plant.eam.authz.api.UserScopeApi;
import com.plant.eam.common.Ids;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.ScopeFilter;
import com.plant.eam.common.security.UserPrincipal;
import com.plant.eam.org.api.OrgUnitReferenceApi;
import com.plant.eam.support.DemoIntegrationTest;
import com.plant.eam.support.DemoScenarioSupport;
import java.time.Clock;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@DemoIntegrationTest
@DisplayName("AC-ASSET-001 组织锁返回时受控撤权与实际PG事务回滚")
class AC_ASSET_001_LocationMaintenanceRevocationTest extends DemoScenarioSupport {
    @Autowired PlatformTransactionManager manager;
    @Autowired Clock clock;
    @Autowired Ids ids;
    @Autowired ApplicationEventPublisher events;

    enum Command {
        CREATE,
        MOVE,
        ENABLE
    }

    @AfterEach
    void clearAuthentication() {
        SecurityContextHolder.clearContext();
    }

    @ParameterizedTest
    @EnumSource(Command.class)
    void revokedRangeAfterReferenceLockRejectsEveryCommand(Command command) {
        exercise(command, false);
    }

    @ParameterizedTest
    @EnumSource(Command.class)
    void revokedPermissionAfterReferenceLockRejectsEveryCommand(Command command) {
        exercise(command, true);
    }

    private void exercise(Command command, boolean permissionRevoked) {
        var fixture = createDemoUsers();
        UUID user = fixture.authorUserId(), owner = fixture.authorOrgId();
        UUID root = location(null, owner, "UNIT", "ACTIVE");
        UUID destination = location(null, owner, "UNIT", "ACTIVE");
        UUID target =
                location(root, owner, "AREA", command == Command.ENABLE ? "DISABLED" : "ACTIVE");
        var principal = new UserPrincipal(user, null, owner, "受控撤权测试", false, List.of());
        SecurityContextHolder.getContext()
                .setAuthentication(
                        new UsernamePasswordAuthenticationToken(
                                principal, null, principal.getAuthorities()));
        var permission = mock(PermissionApi.class);
        var scopes = mock(UserScopeApi.class);
        var references = mock(OrgUnitReferenceApi.class);
        var audit = mock(AuditApi.class);
        var revoked = new AtomicBoolean();
        when(permission.has(eq(user), anyString()))
                .thenAnswer(call -> !permissionRevoked || !revoked.get());
        when(scopes.scopeOf(user, "ASSET_LOCATION", true))
                .thenAnswer(
                        call ->
                                new ScopeFilter(
                                        user,
                                        "ASSET_LOCATION",
                                        Set.of(),
                                        permissionRevoked || !revoked.get()));
        // 仅受控授权切换时点；真实组织锁等待已由Q-435双连接场景验证。
        when(references.lockActive(any()))
                .thenAnswer(
                        call -> {
                            revoked.set(true);
                            return true;
                        });
        var service =
                new LocationMaintenanceService(
                        jdbcTemplate,
                        permission,
                        scopes,
                        references,
                        audit,
                        clock,
                        ids,
                        events,
                        List.of());
        Long beforeCount =
                jdbcTemplate.queryForObject("select count(*) from asset.location", Long.class);
        assertThatThrownBy(
                        () ->
                                new TransactionTemplate(manager)
                                        .executeWithoutResult(
                                                status -> {
                                                    switch (command) {
                                                        case CREATE ->
                                                                service.create(
                                                                        new LocationCreateRequest(
                                                                                UUID.randomUUID()
                                                                                        .toString()
                                                                                        .substring(
                                                                                                0,
                                                                                                20),
                                                                                "AREA",
                                                                                root,
                                                                                null,
                                                                                "撤权创建",
                                                                                null,
                                                                                null,
                                                                                null,
                                                                                null,
                                                                                false,
                                                                                "DESIGN",
                                                                                null,
                                                                                null,
                                                                                0));
                                                        case MOVE ->
                                                                service.move(
                                                                        target,
                                                                        0,
                                                                        destination,
                                                                        "撤权移动");
                                                        case ENABLE ->
                                                                service.status(
                                                                        target, 0, true, "撤权启用");
                                                    }
                                                }))
                .isInstanceOf(BizException.class)
                .satisfies(
                        error ->
                                assertThat(((BizException) error).code())
                                        .isEqualTo(
                                                permissionRevoked ? "COMMON-403" : "COMMON-404"));
        assertThat(revoked).isTrue();
        verify(references).lockActive(owner);
        verifyNoInteractions(audit);
        assertThat(jdbcTemplate.queryForObject("select count(*) from asset.location", Long.class))
                .isEqualTo(beforeCount);
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select version from asset.location where id=?",
                                Integer.class,
                                target))
                .isZero();
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select parent_id from asset.location where id=?",
                                UUID.class,
                                target))
                .isEqualTo(root);
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select status from asset.location where id=?",
                                String.class,
                                target))
                .isEqualTo(command == Command.ENABLE ? "DISABLED" : "ACTIVE");
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select count(*) from asset.location_owner_hist where location_id=?",
                                Long.class,
                                target))
                .isZero();
    }

    UUID location(UUID parent, UUID owner, String type, String status) {
        UUID id = UUID.randomUUID();
        String path = parent == null ? "/" + id + "/" : "/" + parent + "/" + id + "/";
        jdbcTemplate.update(
                "insert into asset.location(id,parent_id,path,depth,node_type,code,name,owner_org_id,effective_owner_org_id,unit_id,status) values(?,?,?,?,?,?,'撤权测试位置',?,?,?,?)",
                id,
                parent,
                path,
                parent == null ? 1 : 2,
                type,
                id.toString().substring(0, 20),
                owner,
                owner,
                parent == null ? id : parent,
                status);
        return id;
    }
}
