package com.plant.eam.specialty.scenario;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.plant.eam.audit.api.AuditApi;
import com.plant.eam.authz.api.DataScopeChecker;
import com.plant.eam.common.api.BizException;
import com.plant.eam.iam.api.CurrentUser;
import com.plant.eam.specialty.api.ProfessionalModel.*;
import com.plant.eam.specialty.app.ComplianceStore;
import com.plant.eam.specialty.app.ProfessionalStore;
import com.plant.eam.support.DemoIntegrationTest;
import com.plant.eam.support.PostgresTestSupport;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

@DemoIntegrationTest
class AC_SPEC_010_OriginalTest extends PostgresTestSupport {
    @Autowired JdbcTemplate db;
    @Autowired PlatformTransactionManager transactions;
    @Autowired ObjectMapper json;
    final UUID id = UUID.randomUUID(), op = UUID.randomUUID(), device = UUID.randomUUID();
    final CurrentUser user =
            new CurrentUser(
                    UUID.randomUUID(),
                    "虚构测厚员",
                    UUID.randomUUID(),
                    UUID.randomUUID(),
                    false,
                    List.of());
    final AuditApi audit = mock(AuditApi.class);
    final OffsetDateTime now = OffsetDateTime.parse("2026-12-01T09:00:00+08:00");
    ComplianceStore identity;
    ProfessionalStore store;

    @BeforeEach
    void prepare() {
        identity =
                spy(
                        new ComplianceStore(
                                db,
                                json,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                audit,
                                Clock.fixed(now.toInstant(), now.getOffset()),
                                null,
                                null));
        doReturn(user).when(identity).actor();
        store =
                spy(
                        new ProfessionalStore(
                                identity,
                                db,
                                json,
                                null,
                                mock(DataScopeChecker.class),
                                null,
                                null,
                                null,
                                audit,
                                null,
                                null));
        doReturn(true).when(store).writable(any());
        doReturn(true).when(store).visible(any());
        when(audit.log(any())).thenReturn(UUID.randomUUID());
        var f = new SpecFile();
        f.id = id;
        f.plan = new SpecPlan();
        f.plan.equipment = device;
        f.plan.kind = "TML";
        f.plan.code = "模拟测点";
        f.owner = user.orgUnitId();
        f.specialty = "STATIC";
        f.domain = "PRODUCTION";
        f.location = UUID.randomUUID();
        f.installation = UUID.randomUUID();
        f.status = "PLANNED";
        f.created = now;
        var input = new SpecInput();
        input.operation = UUID.randomUUID();
        new TransactionTemplate(transactions)
                .executeWithoutResult(
                        tx -> store.persist(f, "register", input, UUID.randomUUID(), user));
    }

    private int record(UUID operation, String note) {
        return Objects.requireNonNull(
                new TransactionTemplate(transactions)
                        .execute(
                                tx -> {
                                    var input = new SpecInput();
                                    input.operation = operation;
                                    input.note = note;
                                    input.version = 0;
                                    var action = "professional/" + id + "/record";
                                    var prior = identity.replay(operation, action, input);
                                    var f = store.raw(id, true);
                                    if (prior != null) {
                                        assertEquals(id, prior);
                                        return f.version;
                                    }
                                    assertEquals(input.version.intValue(), f.version);
                                    f.result = "PASS";
                                    f.observed = now;
                                    store.persist(f, "record", input, UUID.randomUUID(), user);
                                    store.receipt(operation, id, action, input);
                                    return f.version;
                                }));
    }

    @Test
    @DisplayName("AC-SPEC-010 同号并发只入账一次，原版不变，改报文和越界拒绝")
    void replay() throws Exception {
        var barrier = new CyclicBarrier(2);
        Callable<Integer> request =
                () -> {
                    barrier.await(10, TimeUnit.SECONDS);
                    return record(op, "虚构测量");
                };
        try (var executor = Executors.newFixedThreadPool(2)) {
            var first = executor.submit(request);
            var second = executor.submit(request);
            assertEquals(1, first.get(20, TimeUnit.SECONDS).intValue());
            assertEquals(1, second.get(20, TimeUnit.SECONDS).intValue());
        }
        var entries = store.entries(id, null);
        assertEquals(2, entries.size());
        assertEquals("PASS", entries.getFirst().snapshot().result);
        assertNull(entries.getLast().snapshot().result);
        assertThrows(BizException.class, () -> record(op, "另一份数据"));
        assertThrows(BizException.class, () -> store.original(UUID.randomUUID(), id, 1));
        doReturn(false).when(store).visible(any());
        assertThrows(BizException.class, () -> store.original(device, id, 1));
    }

    @Test
    @DisplayName("AC-SPEC-010 审计失败不留结果、回执或新版本")
    void atomic() {
        when(audit.log(any())).thenReturn(null);
        assertThrows(BizException.class, () -> record(op, "模拟测量"));
        assertEquals(0, store.raw(id, false).version);
        assertEquals(1, store.entries(id, null).size());
        assertTrue(
                db.queryForList("select subject from specialty.receipt where op_id=?", op)
                        .isEmpty());
        when(audit.log(any())).thenReturn(UUID.randomUUID());
        assertEquals(1, record(op, "模拟测量"));
    }
}
