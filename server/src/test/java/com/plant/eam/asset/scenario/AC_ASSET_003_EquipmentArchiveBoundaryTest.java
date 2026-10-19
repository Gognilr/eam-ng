package com.plant.eam.asset.scenario;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.plant.eam.asset.api.*;
import com.plant.eam.asset.app.EquipmentArchiveQueryService;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.*;
import java.sql.ResultSet;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import tools.jackson.databind.json.JsonMapper;

@DisplayName("AC-ASSET-003 档案读取后版本/归属/权限/身份变化；受控API，不是真实并发")
class AC_ASSET_003_EquipmentArchiveBoundaryTest {
    final UUID actor = UUID.randomUUID(),
            id = UUID.randomUUID(),
            classId = UUID.randomUUID(),
            owner = UUID.randomUUID();
    final EquipmentApi equipment = mock(EquipmentApi.class);
    final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    final DocScopeApi provider = mock(DocScopeApi.class);

    @BeforeEach
    void setup() {
        identify(actor);
        when(provider.docType()).thenReturn("EQUIPMENT");
        when(equipment.get(id)).thenReturn(core(owner, 0));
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

    EquipmentRef core(UUID organization, int version) {
        return new EquipmentRef(
                id,
                "EQ0000001",
                "测试设备",
                null,
                null,
                classId,
                "S-A",
                "D-A",
                organization,
                null,
                "SCRAPPED",
                "GOOD",
                null,
                false,
                false,
                version,
                List.of());
    }

    @ParameterizedTest
    @ValueSource(strings = {"VERSION", "OWNER", "REVOKE", "IDENTITY"})
    void rejectsChangedReadbackAfterArchiveQuery(String change) throws Exception {
        ResultSet rs = mock(ResultSet.class);
        when(rs.getObject("id", UUID.class)).thenReturn(id);
        when(rs.getObject("class_id", UUID.class)).thenReturn(classId);
        when(rs.getObject("owner_org_id", UUID.class)).thenReturn(owner);
        when(rs.getString("specialty_code")).thenReturn("S-A");
        when(rs.getString("domain_code")).thenReturn("D-A");
        when(jdbc.query(anyString(), any(RowMapper.class), eq(id)))
                .thenAnswer(
                        call -> {
                            RowMapper<EquipmentArchiveRef> mapping = call.getArgument(1);
                            var row = mapping.mapRow(rs, 0);
                            switch (change) {
                                case "VERSION" ->
                                        when(equipment.get(id)).thenReturn(core(owner, 1));
                                case "OWNER" ->
                                        when(equipment.get(id))
                                                .thenReturn(core(UUID.randomUUID(), 0));
                                case "REVOKE" ->
                                        when(equipment.get(id))
                                                .thenThrow(
                                                        new BizException(CommonErrors.NOT_FOUND));
                                case "IDENTITY" -> identify(UUID.randomUUID());
                                default -> throw new AssertionError(change);
                            }
                            return List.of(row);
                        });
        var service =
                new EquipmentArchiveQueryService(
                        jdbc,
                        equipment,
                        JsonMapper.builder().build(),
                        List.of(provider),
                        org.mockito.Mockito.mock(
                                com.plant.eam.asset.app.EquipmentStatusActions.class));
        assertThatThrownBy(() -> service.get(id))
                .isInstanceOfSatisfying(
                        BizException.class,
                        error ->
                                assertThat(error.status().value())
                                        .isEqualTo("IDENTITY".equals(change) ? 403 : 404));
    }
}
