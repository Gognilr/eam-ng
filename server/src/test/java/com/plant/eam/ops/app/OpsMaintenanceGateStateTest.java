package com.plant.eam.ops.app;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.mock;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

class OpsMaintenanceGateStateTest {
    @Test
    @DisplayName("Q-406 未恢复或未开始排空的闸门不能进入ACTIVE")
    void rejectsActivationWithoutDrain() {
        var gate = new OpsMaintenanceGate(mock(JdbcTemplate.class));
        assertThat(gate.isOpen()).isFalse();
        assertThat(gate.tryAcquireWrite()).isNull();
        assertThatThrownBy(gate::activate).isInstanceOf(IllegalStateException.class);
        gate.open();
        assertThatThrownBy(gate::activate).isInstanceOf(IllegalStateException.class);
        assertThat(gate.isOpen()).isTrue();
    }

    @Test
    @DisplayName("Q-406 已准入写入未结束禁止ACTIVE，关闭租约幂等且排空后才开放")
    void activationRequiresQuiescence() throws Exception {
        var gate = new OpsMaintenanceGate(mock(JdbcTemplate.class));
        gate.open();
        var lease = gate.tryAcquireWrite();
        assertThat(lease).isNotNull();
        assertThat(gate.beginDraining()).isTrue();
        assertThat(gate.beginDraining()).isFalse();
        assertThat(gate.tryAcquireWrite()).isNull();
        assertThatThrownBy(gate::activate).isInstanceOf(IllegalStateException.class);
        lease.close();
        lease.close();
        gate.awaitQuiescent();
        gate.activate();
        gate.activate();
        assertThat(gate.isOpen()).isFalse();
        assertThat(gate.tryAcquireWrite()).isNull();
        gate.open();
        try (var next = gate.tryAcquireWrite()) {
            assertThat(next).isNotNull();
        }
    }

    @Test
    @DisplayName("Q-406 排空等待被中断后仍封闭，不能把中断当排空完成")
    void interruptedDrainRetainsAdmission() throws Exception {
        var gate = new OpsMaintenanceGate(mock(JdbcTemplate.class));
        gate.open();
        var lease = gate.tryAcquireWrite();
        assertThat(lease).isNotNull();
        gate.beginDraining();
        var entered = new CountDownLatch(1);
        var interrupted = new AtomicBoolean();
        var waiter =
                new Thread(
                        () -> {
                            entered.countDown();
                            try {
                                gate.awaitQuiescent();
                            } catch (InterruptedException expected) {
                                interrupted.set(true);
                            }
                        });
        waiter.start();
        try {
            assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
            waiter.interrupt();
            waiter.join(5000);
            assertThat(waiter.isAlive()).isFalse();
            assertThat(interrupted.get()).isTrue();
            assertThat(gate.isOpen()).isFalse();
            assertThatThrownBy(gate::activate).isInstanceOf(IllegalStateException.class);
        } finally {
            lease.close();
            waiter.interrupt();
            waiter.join(5000);
        }
        gate.awaitQuiescent();
        gate.activate();
        assertThat(gate.isOpen()).isFalse();
    }
}
