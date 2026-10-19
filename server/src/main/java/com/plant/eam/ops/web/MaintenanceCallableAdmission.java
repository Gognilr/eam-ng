package com.plant.eam.ops.web;

import com.plant.eam.common.security.MaintenanceGate;
import java.util.concurrent.Callable;
import org.springframework.web.context.request.NativeWebRequest;
import org.springframework.web.context.request.async.CallableProcessingInterceptor;

/** Q-402：初次请求链与真实Callable执行均结束后才释放写入准入。 */
final class MaintenanceCallableAdmission implements CallableProcessingInterceptor {
    private final MaintenanceGate.Admission admission;
    private boolean concurrent;
    private boolean filterEnded;
    private boolean executing;
    private boolean terminated;
    private boolean released;

    MaintenanceCallableAdmission(MaintenanceGate.Admission admission) {
        this.admission = admission;
    }

    @Override
    public synchronized <T> void beforeConcurrentHandling(
            NativeWebRequest request, Callable<T> task) {
        if (concurrent || terminated) throw new IllegalStateException("异步写入准入状态不一致");
        concurrent = true;
    }

    @Override
    public synchronized <T> void preProcess(NativeWebRequest request, Callable<T> task) {
        if (!concurrent || terminated || executing || released) {
            throw new IllegalStateException("异步写入已取消或准入已结束");
        }
        executing = true;
    }

    @Override
    public synchronized <T> void postProcess(
            NativeWebRequest request, Callable<T> task, Object result) {
        executing = false;
        terminated = true;
        releaseIfFinished();
    }

    @Override
    public synchronized <T> Object handleTimeout(NativeWebRequest request, Callable<T> task) {
        cancelPending();
        return RESULT_NONE;
    }

    @Override
    public synchronized <T> Object handleError(
            NativeWebRequest request, Callable<T> task, Throwable failure) {
        cancelPending();
        return RESULT_NONE;
    }

    @Override
    public synchronized <T> void afterCompletion(NativeWebRequest request, Callable<T> task) {
        cancelPending();
    }

    synchronized void filterFinished(boolean asyncStarted) {
        filterEnded = true;
        if (concurrent && !asyncStarted) cancelPending();
        releaseIfFinished();
    }

    private void cancelPending() {
        // 超时/断开不证明正在执行的任务退出；未开始的任务不得再进入call。
        if (!executing) terminated = true;
        releaseIfFinished();
    }

    private void releaseIfFinished() {
        if (!released && filterEnded && (!concurrent || terminated)) {
            released = true;
            admission.close();
        }
    }
}
