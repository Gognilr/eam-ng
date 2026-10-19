package com.plant.eam.asset.scenario;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.plant.eam.asset.app.EquipmentSubRowQueryService;
import com.plant.eam.authz.api.*;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import tools.jackson.databind.json.JsonMapper;

@DisplayName("AC-ASSET-003 子表读取授权与拥有方边界；受控API，不是真实并发")
class AC_ASSET_003_EquipmentSubRowBoundaryTest {
    final UUID actor = UUID.randomUUID(), id = UUID.randomUUID();
    final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    final PermissionApi permissions = mock(PermissionApi.class);
    final DataScopeChecker access = mock(DataScopeChecker.class);
    final DocScopeApi owner = mock(DocScopeApi.class);

    @BeforeEach
    void setup() {
        identify(actor);
        when(permissions.has(actor, "asset:equipment:edit")).thenReturn(true);
        when(owner.docType()).thenReturn("EQUIPMENT");
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    void identify(UUID user) {
        SecurityContextHolder.getContext()
                .setAuthentication(
                        UsernamePasswordAuthenticationToken.authenticated(
                                new UserPrincipal(user, null, null, "受控测试", false, List.of()),
                                null,
                                List.of()));
    }

    EquipmentSubRowQueryService service(List<DocScopeApi> providers) {
        return new EquipmentSubRowQueryService(
                jdbc, permissions, access, providers, JsonMapper.builder().build());
    }

    @Test
    void scopeRevokedAfterQueryCannotReturnEmptyAsSuccess() {
        when(jdbc.query(anyString(), any(RowMapper.class), eq(id), eq("EMPTY")))
                .thenAnswer(
                        call -> {
                            doThrow(new BizException(CommonErrors.NOT_FOUND))
                                    .when(access)
                                    .requireRead("EQUIPMENT", id);
                            return List.of();
                        });
        assertThatThrownBy(() -> service(List.of(owner)).list(id, "EMPTY"))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.status().value()).isEqualTo(404));
        verify(access, times(2)).requireRead("EQUIPMENT", id);
    }

    @Test
    void identitySwitchAfterQueryCannotReturnRows() {
        when(jdbc.query(anyString(), any(RowMapper.class), eq(id), eq("EMPTY")))
                .thenAnswer(
                        call -> {
                            identify(UUID.randomUUID());
                            return List.of();
                        });
        assertThatThrownBy(() -> service(List.of(owner)).list(id, "EMPTY"))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.status().value()).isEqualTo(403));
        verify(access).requireRead("EQUIPMENT", id);
    }

    @Test
    void missingOwnerFailsBeforeQuery() {
        assertThatThrownBy(() -> service(List.of()).list(id, "EMPTY"))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.status().value()).isEqualTo(403));
        verifyNoInteractions(jdbc, access);
    }

    @Test
    void duplicateOwnerFailsBeforeQuery() {
        assertThatThrownBy(() -> service(List.of(owner, owner)).list(id, "EMPTY"))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.status().value()).isEqualTo(403));
        verifyNoInteractions(jdbc, access);
    }
}
