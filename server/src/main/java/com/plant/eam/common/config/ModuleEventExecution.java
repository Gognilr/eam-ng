package com.plant.eam.common.config;

import com.zaxxer.hikari.HikariDataSource;
import java.util.concurrent.Executor;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.boot.autoconfigure.context.LifecycleProperties;
import org.springframework.boot.task.ThreadPoolTaskExecutorBuilder;
import org.springframework.context.SmartLifecycle;
import org.springframework.scheduling.annotation.AsyncConfigurer;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Component;

/** 未指定执行器的异步方法是 Modulith 的提交后监听。检索、打印等显式注入的 applicationTaskExecutor 不共用此队列。 */
@Component
final class ModuleEventExecution implements AsyncConfigurer, SmartLifecycle, DisposableBean {

    private final ThreadPoolTaskExecutor executor;

    ModuleEventExecution(
            HikariDataSource pool,
            ThreadPoolTaskExecutorBuilder builder,
            LifecycleProperties lifecycle) {
        // 每个并发监听可同时占业务事务和登记事务两条连接，再为办理及调度留一份。不改数据源容量。
        int workers = Math.max(1, pool.getMaximumPoolSize() / 3);
        executor =
                builder.corePoolSize(workers)
                        .maxPoolSize(workers)
                        .threadNamePrefix("module-event-")
                        .awaitTermination(true)
                        .awaitTerminationPeriod(lifecycle.getTimeoutPerShutdownPhase())
                        .build();
        executor.initialize();
    }

    @Override
    public Executor getAsyncExecutor() {
        return executor;
    }

    @Override
    public int getPhase() {
        // Web 和任务入口先停，已登记的工作在销毁业务 Bean、登记库和数据源之前排空。
        return 0;
    }

    @Override
    public boolean isRunning() {
        return !executor.getThreadPoolExecutor().isShutdown();
    }

    @Override
    public void start() {
        if (!isRunning()) executor.initialize();
    }

    @Override
    public void stop() {
        executor.shutdown();
    }

    @Override
    public void destroy() {
        if (isRunning()) stop();
    }
}
