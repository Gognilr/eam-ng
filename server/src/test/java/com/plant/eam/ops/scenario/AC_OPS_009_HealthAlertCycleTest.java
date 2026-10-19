package com.plant.eam.ops.scenario;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.plant.eam.common.api.BizException;
import com.plant.eam.notify.api.NotifyApi;
import com.plant.eam.notify.api.NotifyCommand;
import com.plant.eam.ops.api.HealthMonitorView;
import com.plant.eam.ops.app.HealthMonitorStatusService;
import com.plant.eam.ops.infra.WindowsHealthStatusReader;
import com.plant.eam.support.*;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

@DemoIntegrationTest
class AC_OPS_009_HealthAlertCycleTest extends DemoScenarioSupport {
    // 受控Windows读取边界；本测试不验收实际令牌、ACL或服务重启。
    @MockitoBean WindowsHealthStatusReader source;
    @Autowired HealthMonitorStatusService health;

    @MockitoSpyBean(name = "notifyService")
    NotifyApi notifications;

    @AfterEach
    void clearIdentity() {
        org.springframework.security.core.context.SecurityContextHolder.clearContext();
    }

    @Test
    @DisplayName("AC-OPS-009 无接收人、配置失败回滚、周期去重、维护保留及恢复新周期；受控Windows边界另验")
    void durableCycleAndFailedNotificationAreRetriedWithoutDuplicates() throws Exception {
        var users = createDemoUsers();
        state("DOWN", true);
        health.scan();
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select active and not notified from sys.ops_health_alert where code='LOCAL_HEALTH'",
                                Boolean.class))
                .isTrue();
        grantUserPermission(users.authorUserId(), "ops:health:view");
        var session = login(users.authorUsername(), users.authorPassword());
        org.springframework.security.core.context.SecurityContextHolder.setContext(
                (org.springframework.security.core.context.SecurityContext)
                        session.getAttribute("SPRING_SECURITY_CONTEXT"));
        jdbcTemplate.update(
                "update sys.cfg_param set value=? where code=?", "{invalid}", "ops.health.notice");
        assertThatThrownBy(health::scan).isInstanceOf(BizException.class);
        assertThat(count(users.authorUserId())).isZero();
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select active and not notified from sys.ops_health_alert where code='LOCAL_HEALTH'",
                                Boolean.class))
                .isTrue();
        jdbcTemplate.update(
                "update sys.cfg_param set value=null where code=?", "ops.health.notice");
        health.scan();
        assertThat(count(users.authorUserId())).isEqualTo(1);
        state("UP", false);
        health.scan();
        state("UNAVAILABLE", true);
        health.scan();
        var cycle =
                jdbcTemplate.queryForObject(
                        "select cycle_id from sys.ops_health_alert where code='LOCAL_HEALTH'",
                        java.util.UUID.class);
        assertThat(cycle).isNotNull();
        assertThat(count(users.authorUserId())).isEqualTo(2);
        health.scan();
        assertThat(count(users.authorUserId())).isEqualTo(2);
        state("SKIPPED_MAINTENANCE", false);
        health.scan();
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select active and notified from sys.ops_health_alert where code='LOCAL_HEALTH'",
                                Boolean.class))
                .isTrue();
        state("UP", false);
        health.scan();
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select not active and not notified and cycle_id is null from sys.ops_health_alert where code='LOCAL_HEALTH'",
                                Boolean.class))
                .isTrue();
        state("STALE", true);
        health.scan();
        assertThat(count(users.authorUserId())).isEqualTo(3);
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select cycle_id from sys.ops_health_alert where code='LOCAL_HEALTH'",
                                java.util.UUID.class))
                .isNotEqualTo(cycle);

        verifyNotificationRollbackAndRetry(users.authorUserId());
        verifyConcurrentScans(users.authorUserId());
        assertThat(health.state().notificationRecorded()).isTrue();
        clearInvocations(source);
        doAnswer(
                        invocation -> {
                            // 撤权在独立连接提交；不能在state只读事务中伪造写入。
                            try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
                                executor.submit(() -> revoke(users.authorUserId()))
                                        .get(10, TimeUnit.SECONDS);
                            }
                            return new HealthMonitorView(
                                    "UP", null, 0, false, false, false, false, false);
                        })
                .when(source)
                .read();
        assertThatThrownBy(health::state).isInstanceOf(BizException.class).hasMessage("没有该运维操作权限");
        verify(source, times(1)).read();
        clearInvocations(source);
        assertThatThrownBy(health::state).isInstanceOf(BizException.class);
        verifyNoInteractions(source);
        mockMvc.perform(get("/api/v1/ops/health-monitor").session(session))
                .andExpect(status().isForbidden());
        verifyNoInteractions(source);
    }

    private void verifyNotificationRollbackAndRetry(UUID recipient) {
        state("UP", false);
        health.scan();
        var before =
                jdbcTemplate.queryForMap(
                        "select active,notified,cycle_id,version,updated_at from sys.ops_health_alert where code='LOCAL_HEALTH'");
        state("UNAVAILABLE", true);
        var failure = new IllegalStateException("受控通知写入后失败");
        doAnswer(
                        invocation -> {
                            invocation.callRealMethod();
                            throw failure;
                        })
                .when(notifications)
                .publish(any(NotifyCommand.class));
        try {
            assertThatThrownBy(health::scan).isSameAs(failure);
            assertThat(count(recipient)).isEqualTo(3);
            assertThat(
                            jdbcTemplate.queryForMap(
                                    "select active,notified,cycle_id,version,updated_at from sys.ops_health_alert where code='LOCAL_HEALTH'"))
                    .isEqualTo(before);
        } finally {
            doCallRealMethod().when(notifications).publish(any(NotifyCommand.class));
        }
        health.scan();
        assertThat(count(recipient)).isEqualTo(4);
        assertThat(health.state().notificationRecorded()).isTrue();
    }

    private void verifyConcurrentScans(UUID recipient) throws Exception {
        state("UP", false);
        health.scan();
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var reads = new AtomicInteger();
        doAnswer(
                        invocation -> {
                            if (reads.incrementAndGet() == 1) {
                                entered.countDown();
                                assertThat(release.await(15, TimeUnit.SECONDS)).isTrue();
                            }
                            return new HealthMonitorView(
                                    "UNAVAILABLE", null, 0, false, false, false, true, false);
                        })
                .when(source)
                .read();
        try (var executor = Executors.newFixedThreadPool(2)) {
            var first = executor.submit(health::scan);
            try {
                assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();
                var second = executor.submit(health::scan);
                var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
                boolean waiting = false;
                while (System.nanoTime() < deadline) {
                    waiting =
                            jdbcTemplate.queryForObject(
                                    "select count(*)>0 from pg_stat_activity where wait_event_type='Lock' and wait_event='advisory' and query like ?",
                                    Boolean.class,
                                    "%ops.health-status-scan%");
                    if (waiting) break;
                    Thread.sleep(10);
                }
                assertThat(waiting).as("第二个实际PG事务必须等待健康扫描锁").isTrue();
                assertThat(reads.get()).isEqualTo(1);
                assertThat(second.isDone()).isFalse();
                release.countDown();
                first.get(10, TimeUnit.SECONDS);
                second.get(10, TimeUnit.SECONDS);
            } finally {
                release.countDown();
            }
        }
        assertThat(reads.get()).isEqualTo(2);
        assertThat(count(recipient)).isEqualTo(5);
    }

    private void revoke(UUID user) {
        jdbcTemplate.update(
                "delete from sys.auth_role_permission where permission_code=? and role_id in (select r.role_id from sys.iam_user u join sys.org_person_post pp on pp.person_id=u.person_id join sys.auth_post_role r on r.post_id=pp.post_id where u.id=?)",
                "ops:health:view",
                user);
        jdbcTemplate.update("update sys.auth_version set version=version+1 where id=1");
    }

    private void state(String status, boolean alarm) {
        doReturn(new HealthMonitorView(status, null, 0, false, false, false, alarm, false))
                .when(source)
                .read();
    }

    private int count(java.util.UUID recipient) {
        return (int)
                notifications.messages(recipient, 1, 100).stream()
                        .filter(message -> message.eventCode().equals("ops.health.failed"))
                        .count();
    }
}
