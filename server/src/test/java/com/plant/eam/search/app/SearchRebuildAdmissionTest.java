package com.plant.eam.search.app;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.plant.eam.authz.api.PermissionApi;
import com.plant.eam.common.Ids;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.*;
import com.plant.eam.search.api.SearchRebuildView;
import java.time.*;
import java.util.*;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.*;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

class SearchRebuildAdmissionTest {
    private final UUID actor = UUID.randomUUID();
    private final UUID job = UUID.randomUUID();
    private final SearchService search = mock(SearchService.class);
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final PermissionApi permissions = mock(PermissionApi.class);
    private final AsyncTaskExecutor executor = mock(AsyncTaskExecutor.class);
    private final MaintenanceGate gate = mock(MaintenanceGate.class);
    private final AtomicInteger leases = new AtomicInteger();
    private final AtomicReference<Runnable> queued = new AtomicReference<>();
    private SearchRebuildCoordinator service;

    @BeforeEach
    void setUp() {
        SecurityContextHolder.getContext()
                .setAuthentication(
                        UsernamePasswordAuthenticationToken.authenticated(
                                new UserPrincipal(actor, null, null, "fixture", false, List.of()),
                                null,
                                List.of()));
        when(permissions.has(actor, "sys:search:admin")).thenReturn(true);
        var ids = mock(Ids.class);
        when(ids.newId()).thenReturn(job);
        when(gate.tryAcquireWrite())
                .thenAnswer(
                        invocation -> {
                            leases.incrementAndGet();
                            AtomicBoolean closed = new AtomicBoolean();
                            return (MaintenanceGate.Admission)
                                    () -> {
                                        if (closed.compareAndSet(false, true))
                                            leases.decrementAndGet();
                                    };
                        });
        doAnswer(
                        invocation -> {
                            queued.set(invocation.getArgument(0));
                            return null;
                        })
                .when(executor)
                .execute(any(Runnable.class));
        when(search.rebuildNow()).thenReturn(3);
        when(jdbc.query(
                        anyString(),
                        org.mockito.ArgumentMatchers.<RowMapper<SearchRebuildView>>any(),
                        any(Object[].class)))
                .thenReturn(List.of(new SearchRebuildView(job, "RUNNING", null, null, null)));
        service =
                new SearchRebuildCoordinator(
                        search,
                        jdbc,
                        permissions,
                        ids,
                        Clock.fixed(Instant.parse("2026-10-01T00:00:00Z"), ZoneOffset.UTC),
                        executor,
                        gate);
    }

    @AfterEach
    void clearIdentity() {
        SecurityContextHolder.clearContext();
    }

    @Test
    @DisplayName("Q-403 重建封闭零创建零提交")
    void closedGateRejects() {
        doReturn(null).when(gate).tryAcquireWrite();
        assertThatThrownBy(service::create).isInstanceOf(BizException.class);
        verifyNoInteractions(jdbc, search, executor);
        assertThat(leases).hasValue(0);
    }

    @Test
    @DisplayName("Q-403 排队和DONE记录写入期间保有准入，退出后释放")
    void successRetainsLeaseThroughStateWrite() {
        service.create();
        assertThat(leases).hasValue(1);
        when(jdbc.update(contains("status='DONE'"), any(Object[].class)))
                .thenAnswer(
                        invocation -> {
                            assertThat(leases).hasValue(1);
                            return 1;
                        });
        queued.get().run();
        verify(search).rebuildNow();
        verify(jdbc).update(contains("status='DONE'"), any(Object[].class));
        assertThat(leases).hasValue(0);
    }

    @Test
    @DisplayName("Q-403 重建失败记录期间保有准入，FAILED后释放")
    void rebuildFailureReleases() {
        when(search.rebuildNow()).thenThrow(new IllegalStateException("测试重建失败"));
        service.create();
        when(jdbc.update(contains("status='FAILED'"), any(Object[].class)))
                .thenAnswer(
                        invocation -> {
                            assertThat(leases).hasValue(1);
                            return 1;
                        });
        queued.get().run();
        verify(jdbc).update(contains("status='FAILED'"), any(Object[].class));
        assertThat(leases).hasValue(0);
    }

    @Test
    @DisplayName("Q-403 失败记录再失败仍释放而不吞异常")
    void failureStateWriteFailureReleases() {
        when(search.rebuildNow()).thenThrow(new IllegalStateException("测试重建失败"));
        service.create();
        var failure = new IllegalArgumentException("测试状态写失败");
        when(jdbc.update(contains("status='FAILED'"), any(Object[].class))).thenThrow(failure);
        assertThatThrownBy(() -> queued.get().run()).isSameAs(failure);
        assertThat(leases).hasValue(0);
    }

    @Test
    @DisplayName("Q-403 创建记录失败零提交并释放")
    void creationFailureReleases() {
        var failure = new IllegalStateException("测试创建失败");
        when(jdbc.update(startsWith("insert"), any(Object[].class))).thenThrow(failure);
        assertThatThrownBy(service::create).isSameAs(failure);
        verifyNoInteractions(executor, search);
        assertThat(leases).hasValue(0);
    }

    @Test
    @DisplayName("Q-403 重建执行器拒绝记录FAILED并释放")
    void rejectedSubmissionReleases() {
        doThrow(new RejectedExecutionException("测试拒绝")).when(executor).execute(any(Runnable.class));
        service.create();
        verify(jdbc).update(contains("status='FAILED'"), any(Object[].class));
        verifyNoInteractions(search);
        assertThat(leases).hasValue(0);
    }

    @Test
    @DisplayName("Q-403 后台重建Error仍释放并保持原Error")
    void errorReleases() {
        var failure = new AssertionError("测试重建错误");
        when(search.rebuildNow()).thenThrow(failure);
        service.create();
        assertThatThrownBy(() -> queued.get().run()).isSameAs(failure);
        assertThat(leases).hasValue(0);
    }
}
