package com.plant.eam.asset.scenario;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.plant.eam.asset.api.*;
import com.plant.eam.asset.app.ManufacturerMaintenanceService;
import com.plant.eam.audit.api.AuditApi;
import com.plant.eam.authz.api.PermissionApi;
import com.plant.eam.common.Ids;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.UserPrincipal;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

@DisplayName("AC-ASSET-012 共享制造商实时权限与身份返回边界，受控API/JDBC")
class AC_ASSET_012_ManufacturerBoundaryTest {
    final UUID user = UUID.randomUUID(), id = UUID.randomUUID();
    final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    final PermissionApi permissions = mock(PermissionApi.class);
    final AuditApi audit = mock(AuditApi.class);
    final Clock clock = Clock.systemUTC();
    final ManufacturerMaintenanceService service =
            new ManufacturerMaintenanceService(jdbc, permissions, audit, clock, new Ids(clock));
    final ManufacturerView row =
            new ManufacturerView(
                    id,
                    "名称",
                    null,
                    null,
                    null,
                    null,
                    true,
                    0,
                    OffsetDateTime.now(clock),
                    user,
                    null,
                    null,
                    List.of());
    final ManufacturerUpdateRequest request =
            new ManufacturerUpdateRequest(0, "修改名称", null, null, null, null);

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setup() {
        login(user);
        when(permissions.has(user, "asset:model:edit")).thenReturn(true);
        when(jdbc.query(anyString(), any(RowMapper.class), eq(id))).thenReturn(List.of(row));
        when(jdbc.query(
                        eq("select id from asset.manufacturer where name=?"),
                        any(RowMapper.class),
                        anyString()))
                .thenReturn(List.of());
        when(jdbc.update(anyString(), any(Object[].class))).thenReturn(1);
        when(audit.log(any())).thenReturn(UUID.randomUUID());
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    void login(UUID actor) {
        var principal = new UserPrincipal(actor, null, null, "受控用户", false, List.of());
        SecurityContextHolder.getContext()
                .setAuthentication(
                        new UsernamePasswordAuthenticationToken(
                                principal, "", principal.getAuthorities()));
    }

    @Test
    @SuppressWarnings("unchecked")
    void readPermissionRevokedBeforeSqlReturns() {
        when(jdbc.query(anyString(), any(RowMapper.class), eq(id)))
                .thenAnswer(
                        call -> {
                            when(permissions.has(user, "asset:model:edit")).thenReturn(false);
                            return List.of(row);
                        });
        assertThatThrownBy(() -> service.get(id)).isInstanceOf(BizException.class);
        verify(jdbc, never()).update(anyString(), any(Object[].class));
    }

    @Test
    @SuppressWarnings("unchecked")
    void lockWaitRevocationBlocksWrite() {
        when(jdbc.query(contains("for update"), any(RowMapper.class), eq(id)))
                .thenAnswer(
                        call -> {
                            when(permissions.has(user, "asset:model:edit")).thenReturn(false);
                            return List.of(row);
                        });
        assertThatThrownBy(() -> service.update(id, request)).isInstanceOf(BizException.class);
        verify(jdbc, never()).update(anyString(), any(Object[].class));
        verifyNoInteractions(audit);
    }

    @Test
    void auditCallbackRevocationRejectsWrittenResult() {
        when(audit.log(any()))
                .thenAnswer(
                        call -> {
                            when(permissions.has(user, "asset:model:edit")).thenReturn(false);
                            return UUID.randomUUID();
                        });
        assertThatThrownBy(() -> service.status(id, 0, false, "受控停用"))
                .isInstanceOf(BizException.class);
        verify(jdbc).update(contains("set enabled="), any(Object[].class));
        verify(audit).log(any());
    }

    @Test
    void permissionProviderSwitchingTrustedIdentityRejectsBeforeSql() {
        when(permissions.has(user, "asset:model:edit"))
                .thenAnswer(
                        call -> {
                            login(UUID.randomUUID());
                            return true;
                        });
        assertThatThrownBy(() -> service.get(id)).isInstanceOf(BizException.class);
        verifyNoInteractions(jdbc, audit);
    }

    @Test
    void missingTrustedPrincipalRejectsBeforeProviders() {
        SecurityContextHolder.clearContext();
        assertThatThrownBy(() -> service.get(id)).isInstanceOf(BizException.class);
        verifyNoInteractions(jdbc, permissions, audit);
    }
}
