package com.plant.eam.schedule.app;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.github.kagkarlsson.scheduler.*;
import com.plant.eam.audit.api.AuditApi;
import com.plant.eam.common.*;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.api.ModuleStatusApi;
import com.plant.eam.common.security.*;
import com.plant.eam.ops.app.OpsMaintenanceGate;
import java.time.Clock;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import javax.sql.DataSource;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.MockedStatic;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

class ScheduleJobAvailabilityTest {
    private final UUID actor = UUID.randomUUID();
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final ScheduleTaskCatalog catalog = mock(ScheduleTaskCatalog.class);
    private final ScheduleJobLogService logs = mock(ScheduleJobLogService.class);
    private final ModuleStatusApi modules = mock(ModuleStatusApi.class);
    private final AuthorityProvider authority = mock(AuthorityProvider.class);
    private final SchedulerClient client = mock(SchedulerClient.class);
    private final ScheduledExecution<Object> execution = mock(ScheduledExecution.class);
    private final OpsMaintenanceGate gate = new OpsMaintenanceGate(jdbc);
    private final AtomicReference<List<String>> permissions =
            new AtomicReference<>(List.of("ops:job:view", "ops:job:run"));
    private ScheduleOperationsService service;
    private MockedStatic<SchedulerClient.Builder> builderMock;

    @BeforeEach
    void setUp() {
        authenticate(actor);
        when(authority.snapshot(any()))
                .thenAnswer(invocation -> new AuthorizationSnapshot(1, permissions.get()));
        ObjectProvider<ScheduleTaskCatalog> provider = mock(ObjectProvider.class);
        when(provider.getObject()).thenReturn(catalog);
        when(catalog.codes()).thenReturn(List.of("fixture.job"));
        when(catalog.ownerOf("fixture.job")).thenReturn("ops");
        when(catalog.tasks()).thenReturn(List.of());
        when(modules.isEnabled("ops")).thenReturn(true);
        when(logs.list("fixture.job", 10)).thenReturn(List.of());
        when(jdbc.queryForObject(anyString(), eq(Integer.class), any(Object[].class)))
                .thenReturn(0);
        when(client.getScheduledExecution(any())).thenReturn(Optional.of(execution));
        var builder = mock(SchedulerClient.Builder.class);
        builderMock = mockStatic(SchedulerClient.Builder.class);
        builderMock
                .when(() -> SchedulerClient.Builder.create(any(DataSource.class), anyList()))
                .thenReturn(builder);
        when(builder.tableName("sys.scheduled_tasks")).thenReturn(builder);
        when(builder.build()).thenReturn(client);
        service =
                new ScheduleOperationsService(
                        provider,
                        mock(Scheduler.class),
                        gate,
                        logs,
                        jdbc,
                        mock(DataSource.class),
                        authority,
                        modules,
                        mock(AuditApi.class),
                        Clock.systemUTC(),
                        mock(Ids.class));
        gate.open();
    }

    @AfterEach
    void clear() {
        builderMock.close();
        SecurityContextHolder.clearContext();
    }

    private void authenticate(UUID id) {
        SecurityContextHolder.getContext()
                .setAuthentication(
                        UsernamePasswordAuthenticationToken.authenticated(
                                new UserPrincipal(id, null, null, "fixture", false, List.of()),
                                null,
                                List.of()));
    }

    private ObjectProvider<ScheduleTaskCatalog> providerForCatalog() {
        ObjectProvider<ScheduleTaskCatalog> provider = mock(ObjectProvider.class);
        when(provider.getObject()).thenReturn(catalog);
        return provider;
    }

    private void noRun() {
        assertThat(service.jobs().getFirst().availableActions()).isEmpty();
    }

    @Test
    @DisplayName("Q-410 OPEN合法周期任务可run")
    void openAllowsRun() {
        assertThat(service.jobs().getFirst().availableActions()).containsExactly("run");
    }

    @ParameterizedTest
    @ValueSource(strings = {"NOT_READY", "DRAINING", "ACTIVE"})
    @DisplayName("Q-410 各封闭状态无run")
    void closedStates(String state) {
        if (state.equals("NOT_READY")) {
            var notReady = new OpsMaintenanceGate(jdbc);
            service =
                    new ScheduleOperationsService(
                            providerForCatalog(),
                            mock(Scheduler.class),
                            notReady,
                            logs,
                            jdbc,
                            mock(DataSource.class),
                            authority,
                            modules,
                            mock(AuditApi.class),
                            Clock.systemUTC(),
                            mock(Ids.class));
        } else {
            assertThat(gate.beginDraining()).isTrue();
            if (state.equals("ACTIVE")) gate.activate();
        }
        noRun();
    }

    @ParameterizedTest
    @ValueSource(strings = {"disabled", "oneTime", "pending", "picked", "missing", "permission"})
    @DisplayName("Q-410 原周期权限模块状态限制保留")
    void originalRestrictions(String restriction) {
        switch (restriction) {
            case "disabled" -> when(modules.isEnabled("ops")).thenReturn(false);
            case "oneTime" -> when(catalog.isOneTime("fixture.job")).thenReturn(true);
            case "pending" ->
                    when(jdbc.queryForObject(anyString(), eq(Integer.class), any(Object[].class)))
                            .thenReturn(1);
            case "picked" -> when(execution.isPicked()).thenReturn(true);
            case "missing" ->
                    when(client.getScheduledExecution(any())).thenReturn(Optional.empty());
            case "permission" -> permissions.set(List.of("ops:job:view"));
            default -> throw new AssertionError("未知测试限制");
        }
        noRun();
    }

    @Test
    @DisplayName("Q-410 查询期间run撤销只移除动作")
    void runRevokedDuringQuery() {
        when(logs.list("fixture.job", 10))
                .thenAnswer(
                        invocation -> {
                            permissions.set(List.of("ops:job:view"));
                            return List.of();
                        });
        noRun();
    }

    @Test
    @DisplayName("Q-410 查询期间view撤销不返回列表")
    void viewRevokedDuringQuery() {
        when(logs.list("fixture.job", 10))
                .thenAnswer(
                        invocation -> {
                            permissions.set(List.of());
                            return List.of();
                        });
        assertThatThrownBy(service::jobs).isInstanceOf(BizException.class);
    }

    @Test
    @DisplayName("Q-410 查询期间换主体不返回列表")
    void subjectChanges() {
        when(logs.list("fixture.job", 10))
                .thenAnswer(
                        invocation -> {
                            authenticate(UUID.randomUUID());
                            return List.of();
                        });
        assertThatThrownBy(service::jobs).isInstanceOf(BizException.class);
    }

    @Test
    @DisplayName("Q-410 查询期间进入维护只移除动作")
    void maintenanceStarts() {
        when(logs.list("fixture.job", 10))
                .thenAnswer(
                        invocation -> {
                            gate.beginDraining();
                            return List.of();
                        });
        noRun();
    }

    @Test
    @DisplayName("Q-410 查询期间权限源失败不能返回列表")
    void providerFails() {
        var failure = new IllegalStateException("测试权限源失败");
        when(logs.list("fixture.job", 10))
                .thenAnswer(
                        invocation -> {
                            when(authority.snapshot(actor)).thenThrow(failure);
                            return List.of();
                        });
        assertThatThrownBy(service::jobs).isSameAs(failure);
    }

    @Test
    @DisplayName("Q-410 查询中获得run不从旧快照新增动作")
    void lateGrantDoesNotAddAction() {
        permissions.set(List.of("ops:job:view"));
        when(logs.list("fixture.job", 10))
                .thenAnswer(
                        invocation -> {
                            permissions.set(List.of("ops:job:view", "ops:job:run"));
                            return List.of();
                        });
        noRun();
    }
}
