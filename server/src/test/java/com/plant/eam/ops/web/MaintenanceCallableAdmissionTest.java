package com.plant.eam.ops.web;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

import com.plant.eam.common.security.MaintenanceGate;
import java.util.concurrent.Callable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class MaintenanceCallableAdmissionTest {
    private final MaintenanceGate.Admission lease = mock(MaintenanceGate.Admission.class);
    private final MaintenanceCallableAdmission interceptor =
            new MaintenanceCallableAdmission(lease);
    private final Callable<String> task = () -> "已完成";

    @Test
    @DisplayName("Q-402 Callable先结束时仍等待初次过滤器退出，释放仅一次")
    void executionEndingFirstStillWaitsForFilter() {
        interceptor.beforeConcurrentHandling(null, task);
        interceptor.preProcess(null, task);
        interceptor.postProcess(null, task, "已完成");
        verifyNoInteractions(lease);
        interceptor.filterFinished(true);
        interceptor.afterCompletion(null, task);
        interceptor.filterFinished(true);
        verify(lease, times(1)).close();
    }

    @Test
    @DisplayName("Q-402 过滤器先退出时持有准入到真实Callable退出")
    void filterEndingFirstStillWaitsForExecution() {
        interceptor.beforeConcurrentHandling(null, task);
        interceptor.preProcess(null, task);
        interceptor.filterFinished(true);
        verifyNoInteractions(lease);
        interceptor.postProcess(null, task, new IllegalStateException("测试任务失败"));
        verify(lease, times(1)).close();
    }

    @Test
    @DisplayName("Q-402 排队超时拒绝任务再进入，过滤器结束后才释放")
    void pendingTimeoutRejectsLateExecution() {
        interceptor.beforeConcurrentHandling(null, task);
        interceptor.handleTimeout(null, task);
        verifyNoInteractions(lease);
        assertThatThrownBy(() -> interceptor.preProcess(null, task))
                .isInstanceOf(IllegalStateException.class);
        interceptor.filterFinished(true);
        interceptor.afterCompletion(null, task);
        verify(lease, times(1)).close();
    }

    @Test
    @DisplayName("Q-402 正在执行的任务超时或断开不能提前释放准入")
    void executingCancellationStillWaitsForExecution() {
        interceptor.beforeConcurrentHandling(null, task);
        interceptor.preProcess(null, task);
        interceptor.filterFinished(true);
        interceptor.handleTimeout(null, task);
        interceptor.handleError(null, task, new IllegalStateException("测试连接失败"));
        interceptor.afterCompletion(null, task);
        verifyNoInteractions(lease);
        interceptor.postProcess(null, task, "已完成");
        verify(lease, times(1)).close();
    }

    @Test
    @DisplayName("Q-402 异步启动失败取消待执行任务，不能越过准入")
    void failedAsyncStartupRejectsPendingExecution() {
        interceptor.beforeConcurrentHandling(null, task);
        interceptor.filterFinished(false);
        assertThatThrownBy(() -> interceptor.preProcess(null, task))
                .isInstanceOf(IllegalStateException.class);
        verify(lease, times(1)).close();
    }

    @Test
    @DisplayName("Q-402 同步结束释放一次，未登记或重复执行失败关闭")
    void synchronousAndInvalidTransitions() {
        assertThatThrownBy(() -> interceptor.preProcess(null, task))
                .isInstanceOf(IllegalStateException.class);
        interceptor.filterFinished(false);
        interceptor.filterFinished(false);
        verify(lease, times(1)).close();
        var other = new MaintenanceCallableAdmission(mock(MaintenanceGate.Admission.class));
        other.beforeConcurrentHandling(null, task);
        assertThatThrownBy(() -> other.beforeConcurrentHandling(null, task))
                .isInstanceOf(IllegalStateException.class);
        other.preProcess(null, task);
        assertThatThrownBy(() -> other.preProcess(null, task))
                .isInstanceOf(IllegalStateException.class);
    }
}
