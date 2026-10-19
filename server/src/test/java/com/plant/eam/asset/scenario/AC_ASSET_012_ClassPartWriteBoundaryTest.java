package com.plant.eam.asset.scenario;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.plant.eam.asset.api.ClassPartCreateRequest;
import com.plant.eam.asset.api.ClassificationApi;
import com.plant.eam.asset.api.ClassificationRef;
import com.plant.eam.asset.app.ClassPartMaintenanceService;
import com.plant.eam.audit.api.AuditApi;
import com.plant.eam.authz.api.PermissionApi;
import com.plant.eam.authz.api.UserScopeApi;
import com.plant.eam.common.Ids;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.ScopeFilter;
import com.plant.eam.common.security.UserPrincipal;
import java.time.Clock;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

@DisplayName("AC-ASSET-012 部位写锁后授权复核，受控API/JDBC")
class AC_ASSET_012_ClassPartWriteBoundaryTest {
    final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    final ClassificationApi classes = mock(ClassificationApi.class);
    final PermissionApi permissions = mock(PermissionApi.class);
    final UserScopeApi scopes = mock(UserScopeApi.class);
    final AuditApi audit = mock(AuditApi.class);
    final UUID actor = UUID.randomUUID(), id = UUID.randomUUID();
    final ClassPartMaintenanceService service =
            new ClassPartMaintenanceService(
                    jdbc,
                    classes,
                    permissions,
                    scopes,
                    audit,
                    Clock.systemUTC(),
                    new Ids(Clock.systemUTC()),
                    mock(com.plant.eam.asset.app.ClassificationCatalogAvailability.class));
    final ClassPartCreateRequest request = new ClassPartCreateRequest("P", "部位", 0);

    @Test
    @SuppressWarnings("unchecked")
    void editPermissionRevokedByFinalScopeProviderDoesNotWrite() {
        var allowed = new java.util.concurrent.atomic.AtomicBoolean(true);
        var calls = new java.util.concurrent.atomic.AtomicInteger();
        when(permissions.has(actor, "asset:class:edit")).thenAnswer(call -> allowed.get());
        when(scopes.scopeOf(actor, "ASSET_CLASS", true))
                .thenAnswer(
                        call -> {
                            if (calls.incrementAndGet() == 3) allowed.set(false);
                            return new ScopeFilter(actor, "ASSET_CLASS", Set.of(), true);
                        });
        when(jdbc.query(anyString(), any(RowMapper.class), eq(id))).thenReturn(List.of(id));
        when(jdbc.query(anyString(), any(RowMapper.class), eq(id), eq("P"))).thenReturn(List.of());
        assertThatThrownBy(() -> service.create(id, request)).isInstanceOf(BizException.class);
        verify(jdbc, never()).update(anyString(), any(Object[].class));
        verifyNoInteractions(audit);
    }

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setup() {
        org.springframework.transaction.support.TransactionSynchronizationManager
                .setActualTransactionActive(true);
        login(actor);
        when(permissions.has(eq(actor), anyString())).thenReturn(true);
        UUID root = UUID.randomUUID(), middle = UUID.randomUUID();
        when(classes.get(root))
                .thenReturn(
                        new ClassificationRef(
                                root,
                                null,
                                "/" + root + "/",
                                1,
                                "R",
                                "专业",
                                "D",
                                "S",
                                null,
                                null,
                                null,
                                0,
                                true,
                                0,
                                List.of()));
        when(classes.get(middle))
                .thenReturn(
                        new ClassificationRef(
                                middle,
                                root,
                                "/" + root + "/" + middle + "/",
                                2,
                                "M",
                                "大类",
                                "D",
                                "S",
                                null,
                                null,
                                null,
                                0,
                                true,
                                0,
                                List.of()));
        when(jdbc.query(anyString(), any(RowMapper.class), any(UUID.class)))
                .thenAnswer(call -> List.of(call.getArgument(2, UUID.class)));
        when(jdbc.queryForObject(anyString(), eq(Boolean.class), any(Object[].class)))
                .thenReturn(true);
        when(classes.get(id))
                .thenReturn(
                        new ClassificationRef(
                                id,
                                middle,
                                "/" + root + "/" + middle + "/" + id + "/",
                                3,
                                "C",
                                "分类",
                                "D",
                                "S",
                                null,
                                null,
                                null,
                                0,
                                true,
                                0,
                                List.of()));
        when(scopes.scopeOf(actor, "ASSET_CLASS", true))
                .thenReturn(new ScopeFilter(actor, "ASSET_CLASS", Set.of(), true));
    }

    @AfterEach
    void clear() {
        org.springframework.transaction.support.TransactionSynchronizationManager
                .setActualTransactionActive(false);
        SecurityContextHolder.clearContext();
    }

    void login(UUID user) {
        var p = new UserPrincipal(user, null, null, "受控身份", false, List.of());
        SecurityContextHolder.getContext()
                .setAuthentication(
                        UsernamePasswordAuthenticationToken.authenticated(p, null, List.of()));
    }

    @Test
    @SuppressWarnings("unchecked")
    void scopeRevokedWhileWaitingForClassLockDoesNotWriteOrAudit() {
        when(jdbc.query(anyString(), any(RowMapper.class), eq(id)))
                .thenAnswer(
                        call -> {
                            when(scopes.scopeOf(actor, "ASSET_CLASS", true))
                                    .thenReturn(
                                            new ScopeFilter(
                                                    actor, "ASSET_CLASS", List.of(), Set.of()));
                            return List.of(id);
                        });
        assertThatThrownBy(() -> service.create(id, request))
                .isInstanceOf(BizException.class)
                .hasMessage("资源不存在");
        verify(jdbc, never()).update(anyString(), any(Object[].class));
        verifyNoInteractions(audit);
    }

    @Test
    @SuppressWarnings("unchecked")
    void identityChangedDuringClassLockIsRejectedBeforeWrite() {
        when(jdbc.query(anyString(), any(RowMapper.class), eq(id)))
                .thenAnswer(
                        call -> {
                            login(UUID.randomUUID());
                            return List.of(id);
                        });
        assertThatThrownBy(() -> service.create(id, request)).isInstanceOf(BizException.class);
        verify(jdbc, never()).update(anyString(), any(Object[].class));
        verifyNoInteractions(audit);
    }

    @Test
    void wrongOrMissingScopeProviderFailsClosedBeforeLock() {
        when(scopes.scopeOf(actor, "ASSET_CLASS", true))
                .thenReturn(new ScopeFilter(UUID.randomUUID(), "ASSET_CLASS", Set.of(), true));
        assertThatThrownBy(() -> service.create(id, request)).isInstanceOf(BizException.class);
        when(scopes.scopeOf(actor, "ASSET_CLASS", true)).thenReturn(null);
        assertThatThrownBy(() -> service.create(id, request)).isInstanceOf(BizException.class);
        verifyNoInteractions(jdbc, audit);
    }

    @Test
    void missingIdentityAndWrongClassProviderFailBeforeLock() {
        SecurityContextHolder.clearContext();
        assertThatThrownBy(() -> service.create(id, request)).isInstanceOf(BizException.class);
        login(actor);
        when(classes.get(id)).thenReturn(null);
        assertThatThrownBy(() -> service.create(id, request)).isInstanceOf(BizException.class);
        verifyNoInteractions(jdbc, audit);
    }
}
