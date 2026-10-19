package com.plant.eam.asset.scenario;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.plant.eam.asset.api.*;
import com.plant.eam.asset.app.ClassificationCatalogAvailability;
import com.plant.eam.asset.app.ModelQueryService;
import com.plant.eam.authz.api.*;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import tools.jackson.databind.ObjectMapper;

@DisplayName("AC-ASSET-012 型号读取间撤权与提供方身份边界，受控API/JDBC")
class AC_ASSET_012_ModelReadBoundaryTest {
    final UUID user = UUID.randomUUID(), id = UUID.randomUUID(), classId = UUID.randomUUID();
    final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    final ClassificationApi classes = mock(ClassificationApi.class);
    final PermissionApi permissions = mock(PermissionApi.class);
    final UserScopeApi scopes = mock(UserScopeApi.class);
    final ModelQueryService service =
            new ModelQueryService(
                    jdbc,
                    classes,
                    permissions,
                    scopes,
                    new ObjectMapper(),
                    mock(ClassificationCatalogAvailability.class));
    final ModelView row =
            new ModelView(
                    id,
                    UUID.randomUUID(),
                    "型号",
                    classId,
                    null,
                    null,
                    null,
                    false,
                    2,
                    null,
                    null,
                    null,
                    null,
                    List.of());
    final ClassificationRef parent =
            new ClassificationRef(
                    classId, null, "/", 3, "C", "子类", "D", "S", null, null, null, 0, false, 0,
                    List.of());

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setup() {
        login(user);
        when(permissions.has(eq(user), anyString())).thenReturn(true);
        when(scopes.scopeOf(user, "ASSET_CLASS", false))
                .thenReturn(new ScopeFilter(user, "ASSET_CLASS", Set.of(), true));
        when(scopes.scopeOf(user, "ASSET_CLASS", true))
                .thenReturn(new ScopeFilter(user, "ASSET_CLASS", List.of(), Set.of()));
        when(classes.get(classId)).thenReturn(parent);
        when(jdbc.query(anyString(), any(RowMapper.class), eq(id), anyString()))
                .thenReturn(List.of(row));
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    void login(UUID id) {
        var p = new UserPrincipal(id, null, null, "受控用户", false, List.of());
        SecurityContextHolder.getContext()
                .setAuthentication(
                        new UsernamePasswordAuthenticationToken(p, "", p.getAuthorities()));
    }

    @Test
    void missingIdentityHasNoSqlOrProviderAccess() {
        SecurityContextHolder.clearContext();
        assertThatThrownBy(() -> service.get(id))
                .isInstanceOfSatisfying(
                        BizException.class,
                        e ->
                                org.assertj.core.api.Assertions.assertThat(e.code())
                                        .isEqualTo("COMMON-401"));
        verifyNoInteractions(jdbc, classes, scopes, permissions);
    }

    @Test
    void wrongScopeProviderFailsBeforeSql() {
        when(scopes.scopeOf(user, "ASSET_CLASS", false))
                .thenReturn(new ScopeFilter(UUID.randomUUID(), "ASSET_CLASS", Set.of(), true));
        denied();
        verifyNoInteractions(jdbc, classes);
    }

    @Test
    @SuppressWarnings("unchecked")
    void permissionRevokedAsSqlReturns() {
        when(jdbc.query(anyString(), any(RowMapper.class), eq(id), anyString()))
                .thenAnswer(
                        call -> {
                            when(permissions.has(user, "asset:model:edit")).thenReturn(false);
                            return List.of(row);
                        });
        denied();
        verifyNoInteractions(classes);
    }

    @Test
    void rangeRevokedAsClassificationProviderReturns() {
        when(classes.get(classId))
                .thenAnswer(
                        call -> {
                            when(scopes.scopeOf(user, "ASSET_CLASS", false))
                                    .thenReturn(
                                            new ScopeFilter(
                                                    user, "ASSET_CLASS", List.of(), Set.of()));
                            return parent;
                        });
        assertThatThrownBy(() -> service.get(id))
                .isInstanceOfSatisfying(
                        BizException.class,
                        e ->
                                org.assertj.core.api.Assertions.assertThat(e.code())
                                        .isEqualTo("COMMON-404"));
    }

    @Test
    void classificationProviderSwitchingIdentityIsRejected() {
        when(classes.get(classId))
                .thenAnswer(
                        call -> {
                            login(UUID.randomUUID());
                            return parent;
                        });
        denied();
    }

    @Test
    void nullOrWrongClassificationProviderIsRejected() {
        when(classes.get(classId)).thenReturn(null);
        denied();
        when(classes.get(classId))
                .thenReturn(
                        new ClassificationRef(
                                UUID.randomUUID(),
                                null,
                                "/",
                                3,
                                "C",
                                "错分类",
                                "D",
                                "S",
                                null,
                                null,
                                null,
                                0,
                                true,
                                0,
                                List.of()));
        denied();
    }

    @Test
    void scopeProviderSwitchingIdentityIsRejectedBeforeSql() {
        when(scopes.scopeOf(user, "ASSET_CLASS", false))
                .thenAnswer(
                        call -> {
                            login(UUID.randomUUID());
                            return new ScopeFilter(user, "ASSET_CLASS", Set.of(), true);
                        });
        denied();
        verifyNoInteractions(jdbc, classes);
    }

    @Test
    void listCountCallbackRevocationRejectsCountAndRows() {
        when(jdbc.queryForObject(anyString(), eq(Long.class), eq(classId), anyString()))
                .thenAnswer(
                        call -> {
                            when(permissions.has(user, "asset:model:edit")).thenReturn(false);
                            return 1L;
                        });
        assertThatThrownBy(() -> service.list(classId, 1, 20))
                .isInstanceOfSatisfying(
                        BizException.class,
                        e ->
                                org.assertj.core.api.Assertions.assertThat(e.code())
                                        .isEqualTo("COMMON-403"));
        verify(jdbc).queryForObject(anyString(), eq(Long.class), eq(classId), anyString());
        verifyNoMoreInteractions(jdbc);
    }

    @Test
    void validReadWithoutWriteGrantKeepsHistoryAndNoActions() {
        org.assertj.core.api.Assertions.assertThat(service.get(id).availableActions()).isEmpty();
    }

    @Test
    void missingWriteScopeProviderCannotDeclareActions() {
        when(scopes.scopeOf(user, "ASSET_CLASS", true)).thenReturn(null);
        denied();
    }

    @Test
    void wrongWriteScopeProviderCannotDeclareActions() {
        when(scopes.scopeOf(user, "ASSET_CLASS", true))
                .thenReturn(new ScopeFilter(UUID.randomUUID(), "ASSET_CLASS", List.of(), Set.of()));
        denied();
    }

    @Test
    void writeScopeProviderIdentitySwitchCannotDeclareActions() {
        when(scopes.scopeOf(user, "ASSET_CLASS", true))
                .thenAnswer(
                        call -> {
                            login(UUID.randomUUID());
                            return new ScopeFilter(user, "ASSET_CLASS", List.of(), Set.of());
                        });
        denied();
    }

    void denied() {
        assertThatThrownBy(() -> service.get(id))
                .isInstanceOfSatisfying(
                        BizException.class,
                        e ->
                                org.assertj.core.api.Assertions.assertThat(e.code())
                                        .isEqualTo("COMMON-403"));
    }
}
