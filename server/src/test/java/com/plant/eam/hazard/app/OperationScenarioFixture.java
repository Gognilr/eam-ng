package com.plant.eam.hazard.app;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.plant.eam.audit.api.AuditApi;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.UserPrincipal;
import com.plant.eam.support.PostgresTestSupport;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

public abstract class OperationScenarioFixture extends PostgresTestSupport {
    @Autowired PreventionStore store;
    @Autowired PlatformTransactionManager transactions;

    private UserPrincipal user() {
        return new UserPrincipal(
                UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), "模拟办理人", false, List.of());
    }

    private PreventionStore withAudit(AuditApi audit) {
        return new PreventionStore(
                store.access,
                store.json,
                store.catalog,
                store.users,
                store.org,
                store.clock,
                store.ids,
                store.status,
                store.switches,
                audit,
                store.notify);
    }

    protected final void verifyConcurrentReceipt() throws Exception {
        var audit = mock(AuditApi.class);
        when(audit.log(any())).thenReturn(UUID.randomUUID());
        var ledger = withAudit(audit);
        var tx = new TransactionTemplate(transactions);
        var actor = user();
        var key = UUID.randomUUID();
        var count = new AtomicInteger();
        var barrier = new CyclicBarrier(2);
        Callable<UUID> submit =
                () -> {
                    barrier.await(10, TimeUnit.SECONDS);
                    return tx.execute(
                            status ->
                                    ledger.once(
                                            key,
                                            actor,
                                            "visit",
                                            "同一原件",
                                            () -> {
                                                count.incrementAndGet();
                                                return UUID.randomUUID();
                                            }));
                };
        try (var pool = Executors.newFixedThreadPool(2)) {
            var a = pool.submit(submit);
            var b = pool.submit(submit);
            var id = a.get(20, TimeUnit.SECONDS);
            assertNotNull(id);
            assertEquals(id, b.get(20, TimeUnit.SECONDS));
            assertEquals(1, count.get());
            assertEquals(
                    id,
                    store.db.queryForObject(
                            "select subject from hazard.operation where op=?", UUID.class, key));
        }
        verify(audit, times(1)).log(any());
        assertThrows(
                BizException.class,
                () ->
                        tx.execute(
                                status ->
                                        ledger.once(
                                                key, user(), "visit", "同一原件", UUID::randomUUID)));
        assertThrows(
                BizException.class,
                () ->
                        tx.execute(
                                status ->
                                        ledger.once(key, actor, "visit", "改报文", UUID::randomUUID)));
    }

    protected final void verifyRollback() {
        var audit = mock(AuditApi.class);
        var ledger = withAudit(audit);
        var tx = new TransactionTemplate(transactions);
        var actor = user();
        var key = UUID.randomUUID();
        var inner = UUID.randomUUID();
        var id = UUID.randomUUID();
        java.util.function.Supplier<UUID> write =
                () ->
                        tx.execute(
                                status ->
                                        ledger.once(
                                                key,
                                                actor,
                                                "work",
                                                "本轮",
                                                () ->
                                                        ledger.once(
                                                                inner, actor, "target", "原件",
                                                                () -> id)));
        when(audit.log(any()))
                .thenReturn(UUID.randomUUID())
                .thenReturn(null)
                .thenReturn(UUID.randomUUID());
        assertThrows(BizException.class, write::get);
        assertEquals(
                0,
                store.db.queryForObject(
                        "select count(*) from hazard.operation where op in (?,?)",
                        Integer.class,
                        key,
                        inner));
        assertEquals(id, write.get());
        assertEquals(id, write.get());
        assertEquals(
                2,
                store.db.queryForObject(
                        "select count(*) from hazard.operation where op in (?,?)",
                        Integer.class,
                        key,
                        inner));
    }
}
