package com.plant.eam.ops.app;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.plant.eam.authz.api.PermissionApi;
import com.plant.eam.common.Ids;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.UserPrincipal;
import com.plant.eam.ops.api.ReleaseView;
import java.time.Clock;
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

class ReleaseReaderAuthorizationTest {
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final PermissionApi permissions = mock(PermissionApi.class);
    private final UUID actor = UUID.randomUUID();
    private final List<ReleaseView> rows =
            List.of(new ReleaseView(UUID.randomUUID(), "fixture", null, null, null, null));
    private final ReleaseService service =
            new ReleaseService(jdbc, mock(Ids.class), Clock.systemUTC(), permissions);

    @BeforeEach
    void setUp() {
        authenticate(actor);
        when(permissions.has(actor, "ops:health:view")).thenReturn(true);
        when(jdbc.query(
                        anyString(),
                        org.mockito.ArgumentMatchers.<RowMapper<ReleaseView>>any(),
                        any(Object[].class)))
                .thenReturn(rows);
    }

    @AfterEach
    void clearIdentity() {
        SecurityContextHolder.clearContext();
    }

    private void authenticate(UUID id) {
        var principal = new UserPrincipal(id, null, null, "fixture", false, List.of());
        SecurityContextHolder.getContext()
                .setAuthentication(
                        UsernamePasswordAuthenticationToken.authenticated(
                                principal, null, List.of()));
    }

    @Test
    @DisplayName("Q-408 合法同主体查询前后均复核且返回原记录")
    void returnsOnlyAfterBothChecks() {
        assertThat(service.list(12)).containsExactlyElementsOf(rows);
        verify(permissions, times(2)).has(actor, "ops:health:view");
        verify(jdbc)
                .query(
                        eq("select * from sys.ops_release order by release_order desc limit ?"),
                        org.mockito.ArgumentMatchers.<RowMapper<ReleaseView>>any(),
                        eq(12));
    }

    @Test
    @DisplayName("Q-408 已注销主体对象不得查询数据库")
    void rejectsUnauthenticatedPrincipal() {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        auth.setAuthenticated(false);
        assertThatThrownBy(() -> service.list(12)).isInstanceOf(BizException.class);
        verifyNoInteractions(jdbc, permissions);
    }

    @Test
    @DisplayName("Q-408 查询前撤权不读取记录")
    void rejectsMissingPermission() {
        when(permissions.has(actor, "ops:health:view")).thenReturn(false);
        assertThatThrownBy(() -> service.list(12)).isInstanceOf(BizException.class);
        verifyNoInteractions(jdbc);
    }

    @Test
    @DisplayName("Q-408 查询后撤权不能返回已读列表")
    void rejectsRevocationAfterQuery() {
        when(permissions.has(actor, "ops:health:view")).thenReturn(true, false);
        assertThatThrownBy(() -> service.list(12)).isInstanceOf(BizException.class);
        verify(jdbc)
                .query(
                        anyString(),
                        org.mockito.ArgumentMatchers.<RowMapper<ReleaseView>>any(),
                        eq(12));
    }

    @Test
    @DisplayName("Q-408 查询中换为另一合法主体也不得返回")
    void rejectsSubjectChange() {
        UUID other = UUID.randomUUID();
        when(permissions.has(other, "ops:health:view")).thenReturn(true);
        when(jdbc.query(
                        anyString(),
                        org.mockito.ArgumentMatchers.<RowMapper<ReleaseView>>any(),
                        any(Object[].class)))
                .thenAnswer(
                        invocation -> {
                            authenticate(other);
                            return rows;
                        });
        assertThatThrownBy(() -> service.list(12)).isInstanceOf(BizException.class);
        verify(permissions).has(other, "ops:health:view");
    }

    @Test
    @DisplayName("Q-408 查询后身份注销不得返回")
    void rejectsLogoutAfterQuery() {
        when(jdbc.query(
                        anyString(),
                        org.mockito.ArgumentMatchers.<RowMapper<ReleaseView>>any(),
                        any(Object[].class)))
                .thenAnswer(
                        invocation -> {
                            SecurityContextHolder.clearContext();
                            return rows;
                        });
        assertThatThrownBy(() -> service.list(12)).isInstanceOf(BizException.class);
    }

    @Test
    @DisplayName("Q-408 权限源二次失败保留原失败且不返回缓存")
    void preservesProviderFailure() {
        var failure = new IllegalStateException("测试权限源失败");
        when(permissions.has(actor, "ops:health:view")).thenReturn(true).thenThrow(failure);
        assertThatThrownBy(() -> service.list(12)).isSameAs(failure);
    }

    @Test
    @DisplayName("Q-408 无效分页不得查询且资源上界保留")
    void rejectsInvalidPageBudget() {
        assertThatThrownBy(() -> service.list(0)).isInstanceOf(BizException.class);
        assertThatThrownBy(() -> service.list(501)).isInstanceOf(BizException.class);
        verifyNoInteractions(jdbc);
        assertThat(service.list(500)).containsExactlyElementsOf(rows);
    }
}
