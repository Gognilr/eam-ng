package com.plant.eam.audit.scenario;

import static org.assertj.core.api.Assertions.*;

import com.plant.eam.audit.api.AuditCommand;
import com.plant.eam.audit.app.AuditHashService;
import com.plant.eam.support.*;
import java.time.OffsetDateTime;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@DemoIntegrationTest
class AC_AUD_001_ConcurrentAppendTest extends PostgresTestSupport {
    @Autowired AuditHashService audit;
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager transactions;

    @Test
    @DisplayName("AC-AUD-001 并发事务追加与封存共享锁，提交后前缀有序且可校验")
    void serializesConcurrentTransactions() throws Exception {
        CountDownLatch firstWritten = new CountDownLatch(1),
                releaseFirst = new CountDownLatch(1),
                secondStarted = new CountDownLatch(1);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<UUID> first =
                    executor.submit(
                            () ->
                                    new TransactionTemplate(transactions)
                                            .execute(
                                                    status -> {
                                                        UUID id = append("test.concurrent.first");
                                                        firstWritten.countDown();
                                                        try {
                                                            if (!releaseFirst.await(
                                                                    10, TimeUnit.SECONDS))
                                                                throw new IllegalStateException(
                                                                        "并发夹具超时");
                                                        } catch (InterruptedException e) {
                                                            Thread.currentThread().interrupt();
                                                            throw new IllegalStateException(e);
                                                        }
                                                        return id;
                                                    }));
            assertThat(firstWritten.await(10, TimeUnit.SECONDS)).isTrue();
            Future<UUID> second =
                    executor.submit(
                            () ->
                                    new TransactionTemplate(transactions)
                                            .execute(
                                                    status -> {
                                                        secondStarted.countDown();
                                                        return append("test.concurrent.second");
                                                    }));
            try {
                assertThat(secondStarted.await(10, TimeUnit.SECONDS)).isTrue();
                assertThatThrownBy(() -> second.get(100, TimeUnit.MILLISECONDS))
                        .isInstanceOf(TimeoutException.class);
                assertThat(audit.sealPending()).isZero();
            } finally {
                releaseFirst.countDown();
            }
            UUID a = first.get(10, TimeUnit.SECONDS), b = second.get(10, TimeUnit.SECONDS);
            OffsetDateTime before =
                    jdbc.queryForObject(
                            "select logged_at from sys.aud_log where id = ?",
                            OffsetDateTime.class,
                            a);
            OffsetDateTime after =
                    jdbc.queryForObject(
                            "select logged_at from sys.aud_log where id = ?",
                            OffsetDateTime.class,
                            b);
            assertThat(after).isAfter(before);
            audit.sealPending();
            assertThat(audit.verifyAll().valid()).isTrue();
        } finally {
            releaseFirst.countDown();
        }
    }

    private UUID append(String action) {
        return audit.log(
                new AuditCommand(
                        "SYSTEM",
                        action,
                        "audit",
                        null,
                        null,
                        null,
                        null,
                        "并发测试",
                        Map.of("safe", true)));
    }
}
