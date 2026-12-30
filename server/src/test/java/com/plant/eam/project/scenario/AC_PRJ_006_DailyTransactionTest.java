package com.plant.eam.project.scenario;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.plant.eam.audit.api.AuditApi;
import com.plant.eam.authz.api.DataScopeChecker;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.iam.api.CurrentUser;
import com.plant.eam.project.api.ProjectModel.ProjectFile;
import com.plant.eam.project.api.Turnaround.*;
import com.plant.eam.project.app.*;
import com.plant.eam.support.DemoIntegrationTest;
import com.plant.eam.support.PostgresTestSupport;
import java.time.Clock;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

@DemoIntegrationTest
class AC_PRJ_006_DailyTransactionTest extends PostgresTestSupport {
    @Autowired JdbcTemplate db;
    @Autowired ObjectMapper json;
    @Autowired PlatformTransactionManager transactions;
    final UUID operation = UUID.randomUUID(),
            project = UUID.randomUUID(),
            item = UUID.randomUUID(),
            order = UUID.randomUUID();
    final CurrentUser actor =
            new CurrentUser(
                    UUID.randomUUID(),
                    "虚构填报人",
                    UUID.randomUUID(),
                    UUID.randomUUID(),
                    false,
                    List.of());
    final AuditApi audit = mock(AuditApi.class);
    final DataScopeChecker scope = mock(DataScopeChecker.class);
    ProjectStore store;
    TurnaroundRecords records;
    TransactionTemplate tx;

    @BeforeEach
    void setup() {
        store =
                spy(
                        new ProjectStore(
                                db,
                                json,
                                Clock.systemUTC(),
                                null,
                                null,
                                null,
                                null,
                                null,
                                scope,
                                null,
                                null,
                                audit,
                                null,
                                null,
                                null,
                                null));
        doReturn(actor).when(store).actor();
        doReturn(actor).when(store).require("project:view");
        doReturn(true).when(store).writable(any());
        when(audit.log(any())).thenAnswer(c -> UUID.randomUUID());
        records = new TurnaroundRecords(db, json, store, scope, null, null, null, null, null, null);
        tx = new TransactionTemplate(transactions);
        tx.executeWithoutResult(
                state -> {
                    var f = new ProjectFile();
                    f.id = project;
                    f.status = "EXECUTE";
                    f.number = "TA-" + project;
                    f.owner = actor.orgUnitId();
                    store.save(f, "create", UUID.randomUUID(), Map.of(), actor);
                });
    }

    private int report(int percent, boolean abort) {
        return tx.execute(
                state -> {
                    var f = store.get(project, true);
                    var data = new Input();
                    data.version = 0;
                    data.percent = percent;
                    data.item = item;
                    data.order = order;
                    if (store.replay(operation, project, "ta-daily", data) != null)
                        return f.version;
                    var d = records.read(project);
                    d.daily.add(
                            new DayReport(
                                    item,
                                    order,
                                    7,
                                    store.today(),
                                    percent,
                                    actor.id(),
                                    store.now(),
                                    store.now(),
                                    "虚构日报"));
                    records.persist(f, d, "daily", operation, data, actor);
                    if (abort) throw new BizException(CommonErrors.VERSION_CONFLICT);
                    return f.version;
                });
    }

    @Test
    @DisplayName("AC-PRJ-006 原号并发只写一份日报和修订，改文及失权后拒绝")
    void retry() throws Exception {
        try (var pool = Executors.newFixedThreadPool(2)) {
            var gate = new CountDownLatch(1);
            Callable<Integer> send =
                    () -> {
                        gate.await();
                        return report(45, false);
                    };
            var first = pool.submit(send);
            var second = pool.submit(send);
            gate.countDown();
            assertEquals(1, first.get(20, TimeUnit.SECONDS));
            assertEquals(1, second.get(20, TimeUnit.SECONDS));
        }
        var rows = records.read(project).daily;
        assertEquals(1, rows.size());
        assertEquals(45, rows.getFirst().percent());
        assertEquals(2, store.history(project).size());
        assertThrows(BizException.class, () -> report(46, false));
        doThrow(new BizException(CommonErrors.NOT_FOUND))
                .when(scope)
                .requireRead("PROJECT", project);
        assertThrows(BizException.class, () -> report(45, false));
    }

    @Test
    @DisplayName("AC-PRJ-006 后续办理失败须连同日报和操作号回滚")
    void rollback() {
        assertThrows(BizException.class, () -> report(90, true));
        assertEquals(0, store.get(project, false).version);
        assertTrue(records.read(project).daily.isEmpty());
        assertEquals(
                0,
                db.queryForObject(
                        "select count(*) from project.revision where op_id=?",
                        Integer.class,
                        operation));
        assertEquals(1, report(90, false));
    }
}
