package com.plant.eam.asset.scenario;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.plant.eam.asset.api.ClassificationApi;
import com.plant.eam.asset.api.ClassificationRef;
import com.plant.eam.asset.api.ClassificationUpdateRequest;
import com.plant.eam.asset.app.ClassificationMaintenanceService;
import com.plant.eam.audit.api.AuditApi;
import com.plant.eam.authz.api.PermissionApi;
import com.plant.eam.authz.api.UserScopeApi;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.ScopeFilter;
import com.plant.eam.common.security.UserPrincipal;
import java.time.Clock;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

@DisplayName("AC-ASSET-012 分类写锁与提供方返回后复核，受控API/JDBC")
class AC_ASSET_012_ClassificationWriteBoundaryTest {
    final UUID actor = UUID.randomUUID(), id = UUID.randomUUID();
    final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    final ClassificationApi classes = mock(ClassificationApi.class);
    final PermissionApi permissions = mock(PermissionApi.class);
    final UserScopeApi scopes = mock(UserScopeApi.class);
    final AuditApi audit = mock(AuditApi.class);
    final ClassificationMaintenanceService service =
            new ClassificationMaintenanceService(
                    jdbc,
                    classes,
                    permissions,
                    scopes,
                    audit,
                    Clock.systemUTC(),
                    mock(com.plant.eam.asset.app.ClassificationCatalogAvailability.class));
    final ClassificationUpdateRequest request = new ClassificationUpdateRequest(0, "修改名称", 3);

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setup() {
        login(actor);
        when(permissions.has(eq(actor), anyString())).thenReturn(true);
        when(classes.get(id))
                .thenReturn(
                        new ClassificationRef(
                                id,
                                null,
                                "/" + id + "/",
                                1,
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
        when(jdbc.query(anyString(), any(RowMapper.class), eq(id))).thenReturn(List.of(id));
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    void login(UUID user) {
        var p = new UserPrincipal(user, null, null, "受控身份", false, List.of());
        SecurityContextHolder.getContext()
                .setAuthentication(
                        UsernamePasswordAuthenticationToken.authenticated(p, null, List.of()));
    }

    @Test
    void editRevokedByScopeAfterLockDoesNotWrite() {
        var allowed = new AtomicBoolean(true);
        var calls = new AtomicInteger();
        when(permissions.has(actor, "asset:class:edit")).thenAnswer(call -> allowed.get());
        when(scopes.scopeOf(actor, "ASSET_CLASS", true))
                .thenAnswer(
                        call -> {
                            if (calls.incrementAndGet() == 2) allowed.set(false);
                            return new ScopeFilter(actor, "ASSET_CLASS", Set.of(), true);
                        });
        assertThatThrownBy(() -> service.update(id, request)).isInstanceOf(BizException.class);
        verify(jdbc, never()).update(anyString(), any(Object[].class));
        verifyNoInteractions(audit);
    }

    @Test
    @SuppressWarnings("unchecked")
    void identityChangedDuringRowLockDoesNotWrite() {
        when(jdbc.query(anyString(), any(RowMapper.class), eq(id)))
                .thenAnswer(
                        call -> {
                            login(UUID.randomUUID());
                            return List.of(id);
                        });
        assertThatThrownBy(() -> service.update(id, request)).isInstanceOf(BizException.class);
        verify(jdbc, never()).update(anyString(), any(Object[].class));
        verifyNoInteractions(audit);
    }

    @Test
    void malformedWriteScopeDoesNotLockOrWrite() {
        when(scopes.scopeOf(actor, "ASSET_CLASS", true))
                .thenReturn(new ScopeFilter(UUID.randomUUID(), "ASSET_CLASS", Set.of(), true));
        assertThatThrownBy(() -> service.update(id, request)).isInstanceOf(BizException.class);
        verifyNoInteractions(jdbc, audit);
    }

    @Test
    void missingPrincipalDoesNotReadOrWrite() {
        SecurityContextHolder.clearContext();
        assertThatThrownBy(() -> service.update(id, request)).isInstanceOf(BizException.class);
        verifyNoInteractions(classes, jdbc, audit);
    }
}
