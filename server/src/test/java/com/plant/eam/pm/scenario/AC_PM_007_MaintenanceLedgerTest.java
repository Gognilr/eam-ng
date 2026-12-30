package com.plant.eam.pm.scenario;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.plant.eam.common.api.BizException;
import com.plant.eam.maint.api.MaintenanceOrderApi;
import com.plant.eam.pm.api.PmModel.*;
import com.plant.eam.pm.app.*;
import com.plant.eam.pm.app.PmStore.*;
import com.plant.eam.support.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@DemoIntegrationTest
class AC_PM_007_MaintenanceLedgerTest extends PostgresTestSupport {
    @Autowired PmStore store;
    @Autowired JdbcTemplate db;
    @Autowired PlatformTransactionManager transactions;

    final UUID actor = UUID.randomUUID();
    final UUID equipment = UUID.randomUUID();
    final Owner owner = new Owner(UUID.randomUUID(), null, null, equipment, null);
    final LocalDate original = LocalDate.of(2026, 12, 29);

    Row create(String key) {
        return store.add(
                "BACKLOG",
                owner,
                UUID.randomUUID(),
                key,
                "虚构停机提报",
                "PENDING",
                Map.of("source", "测试"),
                original,
                null,
                null,
                actor);
    }

    int versions(UUID id) {
        return db.queryForObject(
                "select count(*) from pm.history where kind='BACKLOG' and subject=?",
                Integer.class,
                id);
    }

    @Test
    @DisplayName("AC-PM-007 延期保留基准日，同版本并发只有一个结果，原事务失败不留快照")
    void concurrentDelay() throws Exception {
        var tx = new TransactionTemplate(transactions);
        var key = "fixture/" + UUID.randomUUID();
        var row = tx.execute(status -> create(key));
        var start = new CyclicBarrier(2);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            Callable<Boolean> update =
                    () -> {
                        start.await(10, TimeUnit.SECONDS);
                        try {
                            tx.executeWithoutResult(
                                    status ->
                                            store.save(
                                                    row,
                                                    "DEFERRED",
                                                    null,
                                                    original.plusDays(5),
                                                    null,
                                                    null,
                                                    null,
                                                    actor,
                                                    "defer"));
                            return true;
                        } catch (BizException conflict) {
                            return false;
                        }
                    };
            var a = pool.submit(update);
            var b = pool.submit(update);
            assertThat(List.of(a.get(15, TimeUnit.SECONDS), b.get(15, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(true, false);
        }
        var saved = store.find("BACKLOG", key).orElseThrow();
        assertThat(saved.original()).isEqualTo(original);
        assertThat(saved.start()).isEqualTo(original.plusDays(5));
        assertThat(saved.version()).isEqualTo(row.version() + 1);
        assertThat(versions(row.id())).isEqualTo(2);
        assertThatThrownBy(
                        () ->
                                tx.executeWithoutResult(
                                        status -> {
                                            store.state(saved, "PENDING", actor);
                                            throw new IllegalStateException("模拟下游写入失败");
                                        }))
                .isInstanceOf(IllegalStateException.class);
        assertThat(store.raw("BACKLOG", row.id(), false)).isEqualTo(saved);
        assertThat(versions(row.id())).isEqualTo(2);
    }

    @Test
    @DisplayName("AC-PM-013 工单关单按真实来源回写，错误实物、无凭据和重放均不重复推进")
    void closeOnce() {
        var order = UUID.randomUUID();
        var row =
                store.move(create("fixture/" + order), "GENERATED", order, null, actor, "generate");
        var source = mock(MaintenanceOrderApi.class);
        var desk =
                new DueDesk(
                        store, db, null, null, null, null, null, source, null, null, null, null);
        var closed = new MaintenanceOrderApi.Progress(order, equipment, "CLOSED", store.now(), 3);
        var other =
                new MaintenanceOrderApi.Progress(
                        order, UUID.randomUUID(), "CLOSED", closed.at(), 3);
        when(source.proven(other)).thenReturn(true);
        var tx = new TransactionTemplate(transactions);
        tx.executeWithoutResult(
                st -> {
                    desk.progress(other);
                    desk.progress(closed);
                });
        assertThat(store.raw("BACKLOG", row.id(), false)).isEqualTo(row);
        when(source.proven(closed)).thenReturn(true);
        tx.executeWithoutResult(st -> desk.progress(closed));
        tx.executeWithoutResult(st -> desk.progress(closed));
        var done = store.raw("BACKLOG", row.id(), false);
        assertThat(done.status()).isEqualTo("DONE");
        assertThat(done.version()).isEqualTo(row.version() + 1);
        assertThat(versions(row.id())).isEqualTo(3);
    }

    @Test
    @DisplayName("AC-PM-008 原版宣贯取已投递版本，岗位范围移除或撤权后不能复读")
    void reread() {
        var scope = mock(PmStore.class);
        var source =
                new Procedures(
                        scope,
                        null,
                        null,
                        null,
                        null,
                        mock(com.plant.eam.authz.api.PermissionApi.class));
        var id = UUID.randomUUID();
        var doc =
                new Row(
                        "PROC",
                        id,
                        4,
                        actor,
                        owner,
                        null,
                        "fixture",
                        "发布版一",
                        "RETIRED",
                        "{}",
                        original,
                        null,
                        original,
                        null,
                        null,
                        null,
                        store.now());
        when(scope.active(actor)).thenReturn(true);
        when(scope.has(actor, "proc:view")).thenReturn(true);
        when(scope.rows("PROC", null)).thenReturn(List.of(doc));
        when(scope.today()).thenReturn(original.plusDays(10));
        when(scope.allows(actor, "PROC", id, owner, false)).thenReturn(true, false);
        assertThat(source.readable(actor, id)).isPresent();
        assertThat(source.readable(actor, id)).isEmpty();
        when(scope.has(actor, "proc:view")).thenReturn(false);
        assertThat(source.readable(actor, id)).isEmpty();
        verify(scope, times(2)).rows("PROC", null);
    }
}
