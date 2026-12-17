package com.plant.eam.asset.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.plant.eam.asset.api.EquipmentApi;
import com.plant.eam.asset.api.EquipmentRef;
import com.plant.eam.asset.app.EquipmentHistoryQueryService;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.UserPrincipal;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import tools.jackson.databind.json.JsonMapper;

@DisplayName("AC-ASSET-009 时间线读间父设备授权与身份回执；受控API，不是真实并发")
class AC_ASSET_009_EquipmentTimelineBoundaryTest {
    final UUID actor = UUID.randomUUID(), id = UUID.randomUUID();
    final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    final EquipmentApi equipment = mock(EquipmentApi.class);

    @BeforeEach
    void setup() {
        identify(actor);
        when(equipment.get(id)).thenReturn(reference(id));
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

    EquipmentRef reference(UUID target) {
        return new EquipmentRef(
                target,
                "EQ0000001",
                "测试设备",
                null,
                null,
                UUID.randomUUID(),
                "S-A",
                "D-A",
                null,
                null,
                "SCRAPPED",
                "GOOD",
                null,
                false,
                false,
                0,
                List.of());
    }

    EquipmentHistoryQueryService service() {
        return new EquipmentHistoryQueryService(
                jdbc,
                equipment,
                JsonMapper.builder().build(),
                new com.plant.eam.asset.app.EquipmentEventActions(
                        mock(com.plant.eam.authz.api.PermissionApi.class),
                        mock(com.plant.eam.authz.api.UserScopeApi.class),
                        List.of()));
    }

    @Test
    void withdrawnParentAfterPageReadDoesNotReturnTotal() {
        when(jdbc.query(
                        anyString(),
                        any(RowMapper.class),
                        eq(id),
                        isNull(),
                        isNull(),
                        eq(20),
                        eq(0L)))
                .thenAnswer(
                        call -> {
                            when(equipment.get(id))
                                    .thenThrow(new BizException(CommonErrors.NOT_FOUND));
                            return List.of();
                        });
        assertThatThrownBy(() -> service().timeline(id, null, 1, 20))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.status().value()).isEqualTo(404));
        verify(jdbc)
                .query(
                        anyString(),
                        any(RowMapper.class),
                        eq(id),
                        isNull(),
                        isNull(),
                        eq(20),
                        eq(0L));
        verifyNoMoreInteractions(jdbc);
    }

    @Test
    void identitySwitchAfterPageReadIsRejected() {
        when(jdbc.query(
                        anyString(),
                        any(RowMapper.class),
                        eq(id),
                        isNull(),
                        isNull(),
                        eq(20),
                        eq(0L)))
                .thenAnswer(
                        call -> {
                            identify(UUID.randomUUID());
                            return List.of();
                        });
        assertThatThrownBy(() -> service().timeline(id, null, 1, 20))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.status().value()).isEqualTo(403));
        verify(jdbc)
                .query(
                        anyString(),
                        any(RowMapper.class),
                        eq(id),
                        isNull(),
                        isNull(),
                        eq(20),
                        eq(0L));
        verifyNoMoreInteractions(jdbc);
    }

    @Test
    void wrongParentReceiptFailsBeforeQuery() {
        when(equipment.get(id)).thenReturn(reference(UUID.randomUUID()));
        assertThatThrownBy(() -> service().timeline(id, null, 1, 20))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.status().value()).isEqualTo(403));
        verifyNoInteractions(jdbc);
    }
}
