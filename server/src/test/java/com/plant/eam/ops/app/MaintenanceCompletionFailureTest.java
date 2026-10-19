package com.plant.eam.ops.app;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.plant.eam.audit.api.AuditApi;
import com.plant.eam.authz.api.PermissionApi;
import com.plant.eam.common.Ids;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.UserPrincipal;
import com.plant.eam.config.api.MinimumAppVersionApi;
import com.plant.eam.config.api.ParamApi;
import com.plant.eam.ops.api.MaintenanceNoticeActionRequest;
import com.plant.eam.schedule.api.ScheduleOperationsApi;
import java.sql.ResultSet;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

class MaintenanceCompletionFailureTest {
    private final UUID actor = UUID.randomUUID();
    private final UUID notice = UUID.randomUUID();
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final PermissionApi permissions = mock(PermissionApi.class);
    private final ScheduleOperationsApi schedule = mock(ScheduleOperationsApi.class);
    private final OpsMaintenanceGate gate = spy(new OpsMaintenanceGate(jdbc));
    private MaintenanceNoticeService service;

    @BeforeEach
    void setUp() throws Exception {
        authenticate(actor);
        when(permissions.has(actor, "ops:maintenance:manage")).thenReturn(true);
        var transactions = mock(PlatformTransactionManager.class);
        when(transactions.getTransaction(any()))
                .thenAnswer(invocation -> new SimpleTransactionStatus());
        var time = OffsetDateTime.parse("2026-10-01T00:00:00Z");
        var row = mock(ResultSet.class);
        when(row.getObject("id", UUID.class)).thenReturn(notice);
        when(row.getObject("created_at", OffsetDateTime.class)).thenReturn(time);
        when(row.getObject("planned_start_at", OffsetDateTime.class)).thenReturn(time);
        when(row.getObject("started_at", OffsetDateTime.class)).thenReturn(time);
        when(row.getString("title")).thenReturn("测试维护");
        when(row.getString("status")).thenReturn("ACTIVE");
        when(row.getInt("version")).thenReturn(2);
        when(jdbc.query(anyString(), any(RowMapper.class), any(Object[].class)))
                .thenAnswer(
                        invocation -> {
                            RowMapper<?> mapper = invocation.getArgument(1);
                            return List.of(mapper.mapRow(row, 0));
                        });
        service =
                new MaintenanceNoticeService(
                        jdbc,
                        permissions,
                        transactions,
                        mock(ParamApi.class),
                        mock(MinimumAppVersionApi.class),
                        mock(AuditApi.class),
                        schedule,
                        gate,
                        Clock.fixed(time.toInstant(), ZoneOffset.UTC),
                        mock(Ids.class));
        gate.open();
        assertThat(gate.beginDraining()).isTrue();
    }

    @AfterEach
    void clearIdentityAndInterrupt() {
        SecurityContextHolder.clearContext();
        Thread.interrupted();
    }

    private void authenticate(UUID id) {
        SecurityContextHolder.getContext()
                .setAuthentication(
                        UsernamePasswordAuthenticationToken.authenticated(
                                new UserPrincipal(id, null, null, "fixture", false, List.of()),
                                null,
                                List.of()));
    }

    private void complete() {
        service.complete(notice, new MaintenanceNoticeActionRequest(2));
    }

    private void assertClosedWithoutCompletionWrite() {
        assertThat(gate.isOpen()).isFalse();
        assertThat(gate.tryAcquireWrite()).isNull();
        verify(jdbc, never()).update(anyString(), any(Object[].class));
    }

    @Test
    @DisplayName("Q-409 恢复失败必须补偿暂停且不开放或完成")
    void compensatesResumeFailure() {
        var failure = new IllegalStateException("测试恢复失败");
        doThrow(failure).when(schedule).resumeAfterMaintenance();
        assertThatThrownBy(this::complete).isSameAs(failure);
        var order = inOrder(schedule);
        order.verify(schedule).pauseForMaintenance();
        order.verify(schedule).resumeAfterMaintenance();
        order.verify(schedule).pauseForMaintenance();
        assertClosedWithoutCompletionWrite();
    }

    @Test
    @DisplayName("Q-409 补偿失败作为suppressed而不覆盖恢复原异常")
    void preservesOriginalAndSuppressed() {
        var original = new IllegalStateException("测试恢复失败");
        var compensation = new IllegalArgumentException("测试暂停失败");
        doThrow(original).when(schedule).resumeAfterMaintenance();
        doNothing().doThrow(compensation).when(schedule).pauseForMaintenance();
        assertThatThrownBy(this::complete).isSameAs(original);
        assertThat(original.getSuppressed()).containsExactly(compensation);
        assertClosedWithoutCompletionWrite();
    }

    @Test
    @DisplayName("Q-409 恢复与补偿同异常不得自抑制")
    void avoidsSelfSuppression() {
        var failure = new IllegalStateException("测试共享失败");
        doThrow(failure).when(schedule).resumeAfterMaintenance();
        doNothing().doThrow(failure).when(schedule).pauseForMaintenance();
        assertThatThrownBy(this::complete).isSameAs(failure);
        assertThat(failure.getSuppressed()).isEmpty();
        assertClosedWithoutCompletionWrite();
    }

    @Test
    @DisplayName("Q-409 恢复Error同样补偿且保持封闭")
    void compensatesError() {
        var failure = new AssertionError("测试恢复错误");
        doThrow(failure).when(schedule).resumeAfterMaintenance();
        assertThatThrownBy(this::complete).isSameAs(failure);
        verify(schedule, times(2)).pauseForMaintenance();
        assertClosedWithoutCompletionWrite();
    }

    @Test
    @DisplayName("Q-409 完成持久化调用失败须补偿而不开放")
    void compensatesCompletionWriteFailure() {
        var failure = new IllegalStateException("测试完成写失败");
        when(jdbc.update(anyString(), any(Object[].class))).thenThrow(failure);
        assertThatThrownBy(this::complete).isSameAs(failure);
        verify(schedule).resumeAfterMaintenance();
        verify(schedule, times(2)).pauseForMaintenance();
        assertThat(gate.isOpen()).isFalse();
        assertThat(gate.tryAcquireWrite()).isNull();
    }

    @Test
    @DisplayName("Q-407 排空后撤权拒绝恢复与完成")
    void rejectsRevocationAfterDrain() throws Exception {
        doAnswer(
                        invocation -> {
                            when(permissions.has(actor, "ops:maintenance:manage"))
                                    .thenReturn(false);
                            return invocation.callRealMethod();
                        })
                .when(gate)
                .awaitQuiescent();
        assertThatThrownBy(this::complete).isInstanceOf(BizException.class);
        verify(schedule, never()).resumeAfterMaintenance();
        assertClosedWithoutCompletionWrite();
    }

    @Test
    @DisplayName("Q-407 排空后换为另一合法主体仍拒绝")
    void rejectsSubjectChangeAfterDrain() throws Exception {
        UUID other = UUID.randomUUID();
        when(permissions.has(other, "ops:maintenance:manage")).thenReturn(true);
        doAnswer(
                        invocation -> {
                            authenticate(other);
                            return invocation.callRealMethod();
                        })
                .when(gate)
                .awaitQuiescent();
        assertThatThrownBy(this::complete).isInstanceOf(BizException.class);
        verify(schedule, never()).resumeAfterMaintenance();
        assertClosedWithoutCompletionWrite();
    }

    @Test
    @DisplayName("Q-406 排空中断保留线程中断与封闭且不恢复")
    void interruptionKeepsGateClosed() throws Exception {
        doThrow(new InterruptedException("测试排空中断")).when(gate).awaitQuiescent();
        assertThatThrownBy(this::complete)
                .isInstanceOf(IllegalStateException.class)
                .hasCauseInstanceOf(InterruptedException.class);
        assertThat(Thread.currentThread().isInterrupted()).isTrue();
        verify(schedule, never()).resumeAfterMaintenance();
        assertClosedWithoutCompletionWrite();
    }
}
