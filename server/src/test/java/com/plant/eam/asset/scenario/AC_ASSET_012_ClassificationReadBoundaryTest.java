package com.plant.eam.asset.scenario;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.plant.eam.asset.api.ClassificationRef;
import com.plant.eam.asset.app.ClassificationQueryService;
import com.plant.eam.attr.api.AttrTemplateApi;
import com.plant.eam.authz.api.PermissionApi;
import com.plant.eam.authz.api.UserScopeApi;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.ScopeFilter;
import com.plant.eam.common.security.UserPrincipal;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

@DisplayName("AC-ASSET-012 分类末次读取回调授权复核，受控API/JDBC")
class AC_ASSET_012_ClassificationReadBoundaryTest {
    final UUID actor = UUID.randomUUID(), id = UUID.randomUUID();
    final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    final PermissionApi permissions = mock(PermissionApi.class);
    final UserScopeApi scopes = mock(UserScopeApi.class);
    final AttrTemplateApi templates = mock(AttrTemplateApi.class);
    final ClassificationQueryService service =
            new ClassificationQueryService(
                    jdbc,
                    permissions,
                    scopes,
                    templates,
                    mock(com.plant.eam.asset.app.ClassificationCatalogAvailability.class));
    final AtomicBoolean readable = new AtomicBoolean(true);

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setup() {
        login(actor);
        when(permissions.has(actor, "asset:class:view")).thenAnswer(call -> readable.get());
        var row =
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
                        List.of());
        when(jdbc.query(anyString(), any(RowMapper.class), any(Object[].class)))
                .thenReturn(List.of(row));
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

    void finalCallback(boolean tree, Runnable mutation) {
        var calls = new AtomicInteger();
        when(scopes.scopeOf(actor, "ASSET_CLASS", false))
                .thenAnswer(
                        call -> {
                            if (calls.incrementAndGet() == (tree ? 2 : 3)) mutation.run();
                            return new ScopeFilter(actor, "ASSET_CLASS", Set.of(), true);
                        });
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void permissionRevokedByFinalScopeCallbackDoesNotReturn(boolean tree) {
        finalCallback(tree, () -> readable.set(false));
        assertThatThrownBy(
                        () -> {
                            if (tree) service.tree(null);
                            else service.get(id);
                        })
                .isInstanceOf(BizException.class);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void identityChangedByFinalScopeCallbackDoesNotReturn(boolean tree) {
        finalCallback(tree, () -> login(UUID.randomUUID()));
        assertThatThrownBy(
                        () -> {
                            if (tree) service.tree(null);
                            else service.get(id);
                        })
                .isInstanceOf(BizException.class);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void identityChangedByPermissionProviderDoesNotQuery(boolean tree) {
        when(permissions.has(actor, "asset:class:view"))
                .thenAnswer(
                        call -> {
                            login(UUID.randomUUID());
                            return true;
                        });
        when(scopes.scopeOf(actor, "ASSET_CLASS", false))
                .thenReturn(new ScopeFilter(actor, "ASSET_CLASS", Set.of(), true));
        assertThatThrownBy(
                        () -> {
                            if (tree) service.tree(null);
                            else service.get(id);
                        })
                .isInstanceOf(BizException.class);
        verifyNoInteractions(jdbc);
    }
}
