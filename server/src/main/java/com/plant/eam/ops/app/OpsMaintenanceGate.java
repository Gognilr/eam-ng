package com.plant.eam.ops.app;

import com.plant.eam.common.security.MaintenanceGate;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
public class OpsMaintenanceGate implements MaintenanceGate {

    private final JdbcTemplate jdbc;
    private final ReentrantLock lock = new ReentrantLock(true);
    private final Condition stateChanged = lock.newCondition();
    private State state = State.NOT_READY;
    private int admittedWork;

    public OpsMaintenanceGate(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @jakarta.annotation.PostConstruct
    void restorePersistedState() {
        List<Boolean> activeRows =
                jdbc.query(
                        "select started_at is not null from sys.ops_maintenance_notice where status='ACTIVE'",
                        (rs, rowNum) -> rs.getBoolean(1));
        if (activeRows.size() > 1) {
            throw new IllegalStateException("活动维护公告数量超过一个，拒绝开放系统写入");
        }
        lock.lock();
        try {
            state = activeRows.stream().anyMatch(Boolean::booleanValue) ? State.ACTIVE : State.OPEN;
            stateChanged.signalAll();
        } finally {
            lock.unlock();
        }
    }

    @Override
    public Admission tryAcquireWrite() {
        lock.lock();
        try {
            if (state != State.OPEN) return null;
            admittedWork++;
            return new Lease();
        } finally {
            lock.unlock();
        }
    }

    @Override
    public Admission awaitScheduledAdmission() throws InterruptedException {
        lock.lockInterruptibly();
        try {
            while (state != State.OPEN) stateChanged.await();
            admittedWork++;
            return new Lease();
        } finally {
            lock.unlock();
        }
    }

    @Override
    public boolean beginDraining() {
        lock.lock();
        try {
            if (state != State.OPEN) return false;
            state = State.DRAINING;
            stateChanged.signalAll();
            return true;
        } finally {
            lock.unlock();
        }
    }

    @Override
    public void awaitQuiescent() throws InterruptedException {
        lock.lockInterruptibly();
        try {
            while (admittedWork != 0) stateChanged.await();
        } finally {
            lock.unlock();
        }
    }

    @Override
    public void activate() {
        lock.lock();
        try {
            // Q-406：已ACTIVE只允许零准入幂等确认，不能绕过未结束的排空。
            if ((state != State.DRAINING && state != State.ACTIVE) || admittedWork != 0) {
                throw new IllegalStateException("维护闸门未完成排空，不能进入 ACTIVE");
            }
            state = State.ACTIVE;
            stateChanged.signalAll();
        } finally {
            lock.unlock();
        }
    }

    @Override
    public void open() {
        lock.lock();
        try {
            state = State.OPEN;
            stateChanged.signalAll();
        } finally {
            lock.unlock();
        }
    }

    @Override
    public boolean isOpen() {
        lock.lock();
        try {
            return state == State.OPEN;
        } finally {
            lock.unlock();
        }
    }

    private enum State {
        NOT_READY,
        OPEN,
        DRAINING,
        ACTIVE
    }

    private final class Lease implements Admission {
        private final AtomicBoolean closed = new AtomicBoolean();

        @Override
        public void close() {
            if (!closed.compareAndSet(false, true)) return;
            lock.lock();
            try {
                admittedWork--;
                if (admittedWork < 0) throw new IllegalStateException("维护闸门准入计数不一致");
                if (admittedWork == 0) stateChanged.signalAll();
            } finally {
                lock.unlock();
            }
        }
    }
}
