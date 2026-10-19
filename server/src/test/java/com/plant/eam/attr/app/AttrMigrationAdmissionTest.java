package com.plant.eam.attr.app;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.plant.eam.attr.api.AttrMigrationAccepted;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.MaintenanceGate;
import java.util.UUID;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.*;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.core.task.TaskRejectedException;

class AttrMigrationAdmissionTest {
    private final UUID job = UUID.randomUUID();
    private final AttrMigrationService migration = mock(AttrMigrationService.class);
    private final AttrMigrationWorker worker = mock(AttrMigrationWorker.class);
    private final AsyncTaskExecutor executor = mock(AsyncTaskExecutor.class);
    private final MaintenanceGate gate = mock(MaintenanceGate.class);
    private final AtomicInteger leases = new AtomicInteger();
    private final AtomicReference<Runnable> queued = new AtomicReference<>();
    private final AttrMigrationCoordinator service =
            new AttrMigrationCoordinator(migration, worker, executor, gate);

    @BeforeEach
    void setUp() {
        when(migration.markRunning(job)).thenReturn(new AttrMigrationAccepted(job, "RUNNING"));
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
    }

    @Test
    @DisplayName("Q-404 维护关闭零状态变更零提交")
    void closedGateRejects() {
        doReturn(null).when(gate).tryAcquireWrite();
        assertThatThrownBy(() -> service.run(job)).isInstanceOf(BizException.class);
        verifyNoInteractions(migration, worker, executor);
        assertThat(leases).hasValue(0);
    }

    @Test
    @DisplayName("Q-404 状态变更失败释放且不提交")
    void markRunningFailureReleases() {
        var failure = new IllegalStateException("测试状态失败");
        when(migration.markRunning(job)).thenThrow(failure);
        assertThatThrownBy(() -> service.run(job)).isSameAs(failure);
        verifyNoInteractions(executor, worker);
        assertThat(leases).hasValue(0);
    }

    @Test
    @DisplayName("Q-404 排队与perform调用全程保有租约，退出释放")
    void queueAndWorkerRetainLease() {
        assertThat(service.run(job).status()).isEqualTo("RUNNING");
        assertThat(leases).hasValue(1);
        doAnswer(
                        invocation -> {
                            assertThat(leases).hasValue(1);
                            return null;
                        })
                .when(worker)
                .perform(job);
        queued.get().run();
        verify(worker).perform(job);
        assertThat(leases).hasValue(0);
    }

    @Test
    @DisplayName("Q-404 worker异常仍释放并保持原异常")
    void workerFailureReleases() {
        var failure = new IllegalStateException("测试迁移失败");
        doThrow(failure).when(worker).perform(job);
        service.run(job);
        assertThatThrownBy(() -> queued.get().run()).isSameAs(failure);
        assertThat(leases).hasValue(0);
    }

    @Test
    @DisplayName("Q-404 worker Error退出仍释放")
    void workerErrorReleases() {
        var failure = new AssertionError("测试迁移错误");
        doThrow(failure).when(worker).perform(job);
        service.run(job);
        assertThatThrownBy(() -> queued.get().run()).isSameAs(failure);
        assertThat(leases).hasValue(0);
    }

    @Test
    @DisplayName("Q-404 执行器拒绝记录FAILED且释放")
    void rejectionReleases() {
        doThrow(new TaskRejectedException("测试拒绝")).when(executor).execute(any(Runnable.class));
        assertThat(service.run(job).status()).isEqualTo("FAILED");
        verify(migration).fail(job);
        verifyNoInteractions(worker);
        assertThat(leases).hasValue(0);
    }

    @Test
    @DisplayName("Q-404 拒绝后FAILED记录再失败仍释放")
    void failureRecordingReleases() {
        doThrow(new TaskRejectedException("测试拒绝")).when(executor).execute(any(Runnable.class));
        var failure = new IllegalStateException("测试失败记录异常");
        doThrow(failure).when(migration).fail(job);
        assertThatThrownBy(() -> service.run(job)).isSameAs(failure);
        verifyNoInteractions(worker);
        assertThat(leases).hasValue(0);
    }

    @Test
    @DisplayName("Q-404 实际worker成功调用服务期间保持准入")
    void realWorkerSuccessRetainsLease() {
        var coordinator =
                new AttrMigrationCoordinator(
                        migration, new AttrMigrationWorker(migration), executor, gate);
        coordinator.run(job);
        doAnswer(
                        invocation -> {
                            assertThat(leases).hasValue(1);
                            return null;
                        })
                .when(migration)
                .perform(job);
        queued.get().run();
        verify(migration).perform(job);
        verify(migration, never()).fail(job);
        assertThat(leases).hasValue(0);
    }

    @Test
    @DisplayName("Q-404 实际worker服务失败后的FAILED写调用仍在准入内")
    void realWorkerFailureRecordRetainsLease() {
        var coordinator =
                new AttrMigrationCoordinator(
                        migration, new AttrMigrationWorker(migration), executor, gate);
        doThrow(new IllegalStateException("测试迁移服务失败")).when(migration).perform(job);
        doAnswer(
                        invocation -> {
                            assertThat(leases).hasValue(1);
                            return null;
                        })
                .when(migration)
                .fail(job);
        coordinator.run(job);
        queued.get().run();
        verify(migration).fail(job);
        assertThat(leases).hasValue(0);
    }

    @Test
    @DisplayName("Q-404 实际worker失败记录异常退出仍释放")
    void realWorkerFailureRecordingThrows() {
        var coordinator =
                new AttrMigrationCoordinator(
                        migration, new AttrMigrationWorker(migration), executor, gate);
        doThrow(new IllegalStateException("测试迁移服务失败")).when(migration).perform(job);
        var failure = new IllegalArgumentException("测试失败记录异常");
        doThrow(failure).when(migration).fail(job);
        coordinator.run(job);
        assertThatThrownBy(() -> queued.get().run()).isSameAs(failure);
        assertThat(leases).hasValue(0);
    }

    @Test
    @DisplayName("Q-404 实际worker服务Error保持原Error并释放")
    void realWorkerErrorReleases() {
        var coordinator =
                new AttrMigrationCoordinator(
                        migration, new AttrMigrationWorker(migration), executor, gate);
        var failure = new AssertionError("测试迁移服务错误");
        doThrow(failure).when(migration).perform(job);
        coordinator.run(job);
        assertThatThrownBy(() -> queued.get().run()).isSameAs(failure);
        verify(migration, never()).fail(job);
        assertThat(leases).hasValue(0);
    }
}
