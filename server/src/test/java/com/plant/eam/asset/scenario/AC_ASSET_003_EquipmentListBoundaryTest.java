package com.plant.eam.asset.scenario;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.plant.eam.asset.app.EquipmentQueryService;
import com.plant.eam.authz.api.*;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

@DisplayName("AC-ASSET-003 设备列表计数间授权与身份边界；受控API，不是真实并发")
class AC_ASSET_003_EquipmentListBoundaryTest {
    final UUID actor = UUID.randomUUID();
    final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    final PermissionApi permissions = mock(PermissionApi.class);
    final UserScopeApi scopes = mock(UserScopeApi.class);
    final DataScopeChecker access = mock(DataScopeChecker.class);
    final DocScopeApi owner = mock(DocScopeApi.class);
    final AtomicReference<ScopeFilter> current = new AtomicReference<>();

    @BeforeEach
    void setup() {
        identify(actor);
        current.set(new ScopeFilter(actor, "EQUIPMENT", Set.of(), true));
        when(permissions.has(actor, "asset:equipment:view")).thenReturn(true);
        when(scopes.scopeOf(actor, "EQUIPMENT", false)).thenAnswer(call -> current.get());
        when(owner.docType()).thenReturn("EQUIPMENT");
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    void identify(UUID id) {
        var principal = new UserPrincipal(id, null, null, "受控测试", false, List.of());
        SecurityContextHolder.getContext()
                .setAuthentication(
                        UsernamePasswordAuthenticationToken.authenticated(
                                principal, null, List.of()));
    }

    EquipmentQueryService service(List<DocScopeApi> providers) {
        return new EquipmentQueryService(
                jdbc,
                permissions,
                scopes,
                access,
                providers,
                new tools.jackson.databind.ObjectMapper());
    }

    void forbidden(List<DocScopeApi> providers) {
        assertThatThrownBy(() -> service(providers).list(1, 20))
                .isInstanceOfSatisfying(
                        BizException.class,
                        e ->
                                org.assertj.core.api.Assertions.assertThat(e.status().value())
                                        .isEqualTo(403));
        verifyNoInteractions(jdbc);
    }

    @Test
    void missingOwnerFailsBeforeCounting() {
        forbidden(List.of());
    }

    @Test
    void revokedScopeAfterLookupCannotReturnEmptyAsSuccess() {
        when(jdbc.queryForList(anyString(), eq(UUID.class), anyString()))
                .thenAnswer(
                        call -> {
                            current.set(new ScopeFilter(actor, "EQUIPMENT", Set.of(), false));
                            return List.of();
                        });
        assertThatThrownBy(() -> service(List.of(owner)).byCode("EQ9999999"))
                .isInstanceOfSatisfying(
                        BizException.class,
                        e ->
                                org.assertj.core.api.Assertions.assertThat(e.status().value())
                                        .isEqualTo(404));
        verify(jdbc).queryForList(anyString(), eq(UUID.class), anyString());
        verifyNoMoreInteractions(jdbc);
    }

    @Test
    void duplicateOwnerFailsBeforeCounting() {
        var other = mock(DocScopeApi.class);
        when(other.docType()).thenReturn("EQUIPMENT");
        forbidden(List.of(owner, other));
    }

    @Test
    void wrongScopeActorFailsBeforeCounting() {
        current.set(new ScopeFilter(UUID.randomUUID(), "EQUIPMENT", Set.of(), true));
        forbidden(List.of(owner));
    }

    @Test
    void wrongScopeTypeFailsBeforeCounting() {
        current.set(new ScopeFilter(actor, "ASSET_CLASS", Set.of(), true));
        forbidden(List.of(owner));
    }

    @Test
    void revokedScopeAfterCountNeverReturnsOldTotal() {
        when(jdbc.queryForObject(anyString(), eq(Long.class), anyString()))
                .thenAnswer(
                        call -> {
                            current.set(new ScopeFilter(actor, "EQUIPMENT", Set.of(), false));
                            return 5L;
                        });
        assertThatThrownBy(() -> service(List.of(owner)).list(1, 20))
                .isInstanceOfSatisfying(
                        BizException.class,
                        e ->
                                org.assertj.core.api.Assertions.assertThat(e.status().value())
                                        .isEqualTo(404));
        verify(jdbc).queryForObject(anyString(), eq(Long.class), anyString());
        verifyNoMoreInteractions(jdbc);
    }

    @Test
    void identitySwitchAfterCountIsRejected() {
        when(jdbc.queryForObject(anyString(), eq(Long.class), anyString()))
                .thenAnswer(
                        call -> {
                            identify(UUID.randomUUID());
                            return 5L;
                        });
        assertThatThrownBy(() -> service(List.of(owner)).list(1, 20))
                .isInstanceOfSatisfying(
                        BizException.class,
                        e ->
                                org.assertj.core.api.Assertions.assertThat(e.status().value())
                                        .isEqualTo(403));
        verify(jdbc).queryForObject(anyString(), eq(Long.class), anyString());
        verifyNoMoreInteractions(jdbc);
    }

    @Test
    void removedPermissionAfterCountIsRejected() {
        when(jdbc.queryForObject(anyString(), eq(Long.class), anyString()))
                .thenAnswer(
                        call -> {
                            when(permissions.has(actor, "asset:equipment:view")).thenReturn(false);
                            return 5L;
                        });
        assertThatThrownBy(() -> service(List.of(owner)).list(1, 20))
                .isInstanceOfSatisfying(
                        BizException.class,
                        e ->
                                org.assertj.core.api.Assertions.assertThat(e.status().value())
                                        .isEqualTo(403));
        verify(jdbc).queryForObject(anyString(), eq(Long.class), anyString());
        verifyNoMoreInteractions(jdbc);
    }
}
