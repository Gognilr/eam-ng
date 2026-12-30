package com.plant.eam.specialty.scenario;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.plant.eam.audit.api.AuditApi;
import com.plant.eam.common.api.BizException;
import com.plant.eam.iam.api.CurrentUser;
import com.plant.eam.specialty.app.ComplianceStore;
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
class AC_SPEC_004_ReceiptTest extends PostgresTestSupport {
    @Autowired JdbcTemplate db;
    @Autowired ObjectMapper json;
    @Autowired PlatformTransactionManager transactions;
    private final UUID operation = UUID.randomUUID();
    private final AuditApi audit = mock(AuditApi.class);
    private final CurrentUser actor = user();

    private CurrentUser user() {
        return new CurrentUser(
                UUID.randomUUID(), "虚构检验员", UUID.randomUUID(), UUID.randomUUID(), false, List.of());
    }

    private ComplianceStore store(CurrentUser u) {
        var s =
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
                                Clock.systemUTC(),
                                null,
                                null));
        doReturn(u).when(s).actor();
        return s;
    }

    private UUID send(ComplianceStore s, String report) {
        return new TransactionTemplate(transactions)
                .execute(
                        tx -> {
                            var input = Map.of("reportNo", report);
                            var prior = s.replay(operation, "return", input);
                            if (prior != null) return prior;
                            var subject = UUID.randomUUID();
                            s.save(operation, subject, "return", input);
                            return subject;
                        });
    }

    @Test
    @DisplayName("AC-SPEC-004 并发返回、回执丢失重送、换人和改原件")
    void concurrent() throws Exception {
        when(audit.log(any())).thenReturn(UUID.randomUUID());
        var barrier = new CyclicBarrier(2);
        var service = store(actor);
        Callable<UUID> command =
                () -> {
                    barrier.await(10, TimeUnit.SECONDS);
                    return send(service, "模拟报告甲");
                };
        try (var workers = Executors.newFixedThreadPool(2)) {
            var a = workers.submit(command);
            var b = workers.submit(command);
            var id = a.get(20, TimeUnit.SECONDS);
            assertEquals(id, b.get(20, TimeUnit.SECONDS));
            assertEquals(id, send(service, "模拟报告甲"));
            assertEquals(
                    id,
                    db.queryForObject(
                            "select subject from specialty.receipt where op_id=?",
                            UUID.class,
                            operation));
        }
        verify(audit, times(1)).log(any());
        assertThrows(BizException.class, () -> send(service, "模拟报告乙"));
        assertThrows(BizException.class, () -> send(store(user()), "模拟报告甲"));
    }

    @Test
    @DisplayName("AC-SPEC-004 审计回执缺失回滚，原号可重办")
    void rollback() {
        var service = store(actor);
        assertThrows(BizException.class, () -> send(service, "模拟报告"));
        assertTrue(
                db.queryForList(
                                "select subject from specialty.receipt where op_id=?",
                                UUID.class,
                                operation)
                        .isEmpty());
        when(audit.log(any())).thenReturn(UUID.randomUUID());
        assertNotNull(send(service, "模拟报告"));
    }

    @Test
    @DisplayName("AC-SPEC-005 无范围不能读取他人器具，按编号不暴露对象")
    void invisible() {
        var service = store(actor);
        var id = UUID.randomUUID();
        doReturn(List.of()).when(service).list(id, null, false);
        assertThrows(BizException.class, () -> service.detail(id));
    }
}
