package com.plant.eam.asset.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

import com.plant.eam.asset.api.ClassPartRef;
import com.plant.eam.asset.api.ClassificationApi;
import com.plant.eam.asset.api.ClassificationRef;
import com.plant.eam.asset.app.ClassPartQueryService;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.UserPrincipal;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

@DisplayName("AC-ASSET-012 部位查询继承分类范围；受控API/JDBC，不算真实业务联调")
class AC_ASSET_012_ClassPartQueryTest {
    final ClassificationApi classifications = mock(ClassificationApi.class);
    final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    final UUID classId = UUID.randomUUID();
    final UUID actor = UUID.randomUUID();
    final ClassPartQueryService service = new ClassPartQueryService(jdbc, classifications);

    @BeforeEach
    void login() {
        loginAs(actor);
    }

    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    void loginAs(UUID userId) {
        var principal = new UserPrincipal(userId, null, null, "受控操作人", false, List.of());
        SecurityContextHolder.getContext()
                .setAuthentication(
                        UsernamePasswordAuthenticationToken.authenticated(
                                principal, null, List.of()));
    }

    ClassificationRef classification(UUID id) {
        return new ClassificationRef(
                id,
                null,
                "/" + id + "/",
                3,
                "C-TEST",
                "测试分类",
                "D-TEST",
                "S-TEST",
                null,
                null,
                null,
                0,
                true,
                0,
                List.of());
    }

    @SuppressWarnings("unchecked")
    void rows(List<ClassPartRef> rows) {
        when(jdbc.query(anyString(), any(RowMapper.class), eq(classId))).thenReturn(rows);
    }

    @Test
    void returnsDisabledRowsAndImmutableResultAfterTwoScopeChecks() {
        when(classifications.get(classId)).thenReturn(classification(classId));
        var part = new ClassPartRef(UUID.randomUUID(), classId, "P-TEST", "测试部位", 0, false, 2);
        rows(List.of(part));
        var result = service.list(classId);
        assertThat(result).containsExactly(part);
        assertThatThrownBy(result::clear).isInstanceOf(UnsupportedOperationException.class);
        var order = inOrder(classifications, jdbc);
        order.verify(classifications).get(classId);
        order.verify(jdbc).query(anyString(), any(RowMapper.class), eq(classId));
        order.verify(classifications).get(classId);
    }

    @Test
    void refusesOutsideParentBeforeReadingDictionary() {
        when(classifications.get(classId)).thenThrow(new BizException(CommonErrors.NOT_FOUND));
        assertThatThrownBy(() -> service.list(classId)).isInstanceOf(BizException.class);
        verifyNoInteractions(jdbc);
    }

    @Test
    void refusesRevocationDuringReadWithoutReturningRows() {
        when(classifications.get(classId))
                .thenReturn(classification(classId))
                .thenThrow(new BizException(CommonErrors.NOT_FOUND));
        rows(List.of(new ClassPartRef(UUID.randomUUID(), classId, "P", "部位", 0, true, 0)));
        assertThatThrownBy(() -> service.list(classId)).isInstanceOf(BizException.class);
        verify(classifications, times(2)).get(classId);
    }

    @Test
    @SuppressWarnings("unchecked")
    void refusesIdentitySwitchDuringQuery() {
        when(classifications.get(classId)).thenReturn(classification(classId));
        when(jdbc.query(anyString(), any(RowMapper.class), eq(classId)))
                .thenAnswer(
                        call -> {
                            loginAs(UUID.randomUUID());
                            return List.of();
                        });
        assertThatThrownBy(() -> service.list(classId))
                .isInstanceOf(BizException.class)
                .satisfies(
                        error -> assertThat(((BizException) error).code()).isEqualTo("COMMON-403"));
    }

    @Test
    void refusesAbsentIdentityAndMalformedClassificationProvider() {
        SecurityContextHolder.clearContext();
        assertThatThrownBy(() -> service.list(classId)).isInstanceOf(BizException.class);
        verifyNoInteractions(jdbc, classifications);
        loginAs(actor);
        when(classifications.get(classId))
                .thenReturn(null)
                .thenReturn(classification(UUID.randomUUID()));
        assertThatThrownBy(() -> service.list(classId)).isInstanceOf(BizException.class);
        assertThatThrownBy(() -> service.list(classId)).isInstanceOf(BizException.class);
        verifyNoInteractions(jdbc);
        assertThatThrownBy(() -> new ClassPartQueryService(jdbc, null))
                .isInstanceOf(NullPointerException.class);
    }
}
