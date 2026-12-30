package com.plant.eam.project.scenario;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.plant.eam.audit.api.AuditApi;
import com.plant.eam.authz.api.DataScopeChecker;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.iam.api.CurrentUser;
import com.plant.eam.project.api.ProjectModel.ProjectFile;
import com.plant.eam.project.app.ProjectStore;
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
class AC_PRJ_014_TransactionTest extends PostgresTestSupport {
    @Autowired JdbcTemplate db;
    @Autowired ObjectMapper json;
    @Autowired PlatformTransactionManager transactions;
    private final UUID operation = UUID.randomUUID();
    private final AuditApi audit = mock(AuditApi.class);
    private final DataScopeChecker scope = mock(DataScopeChecker.class);
    private final CurrentUser actor = user();

    private CurrentUser user() {
        return new CurrentUser(
                UUID.randomUUID(), "虚构申请人", UUID.randomUUID(), UUID.randomUUID(), false, List.of());
    }

    private ProjectStore store(CurrentUser u) {
        var s =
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
        doReturn(u).when(s).actor();
        doReturn(true).when(s).writable(any());
        doReturn(u).when(s).require("project:view");
        return s;
    }

    private UUID create(CurrentUser author, String title) {
        var s = store(author);
        return new TransactionTemplate(transactions)
                .execute(
                        tx -> {
                            var body = Map.of("title", title);
                            UUID existing = s.replay(operation, null, "create", body);
                            if (existing != null) return existing;
                            var f = new ProjectFile();
                            f.id = UUID.randomUUID();
                            f.status = "APPLY";
                            f.owner = author.orgUnitId();
                            f.title = title;
                            f.number = "T-" + f.id;
                            s.save(f, "create", operation, body, author);
                            return f.id;
                        });
    }

    @Test
    @DisplayName("AC-PRJ-014 并发同号、改文、换人、越界重放和原件回读")
    void replay() throws Exception {
        when(audit.log(any())).thenReturn(UUID.randomUUID());
        UUID id;
        try (var pool = Executors.newFixedThreadPool(2)) {
            var start = new CountDownLatch(1);
            Callable<UUID> action =
                    () -> {
                        start.await();
                        return create(actor, "虚构技术方案");
                    };
            var first = pool.submit(action);
            var second = pool.submit(action);
            start.countDown();
            id = first.get(20, TimeUnit.SECONDS);
            assertEquals(id, second.get(20, TimeUnit.SECONDS));
        }
        assertEquals(id, create(actor, "虚构技术方案"));
        assertThrows(BizException.class, () -> create(actor, "不同内容"));
        assertThrows(BizException.class, () -> create(user(), "虚构技术方案"));
        var saved = store(actor).get(id, false);
        assertEquals(0, saved.version);
        assertEquals("虚构技术方案", saved.title);
        assertEquals(1, store(actor).history(id).size());
        doThrow(new BizException(CommonErrors.NOT_FOUND)).when(scope).requireWrite("PROJECT", id);
        doThrow(new BizException(CommonErrors.NOT_FOUND)).when(scope).requireRead("PROJECT", id);
        assertThrows(BizException.class, () -> store(actor).get(id, false));
        assertThrows(BizException.class, () -> create(actor, "虚构技术方案"));
    }

    @Test
    @DisplayName("AC-PRJ-014 审计未落库须回滚单据和重放记录")
    void rollback() {
        when(audit.log(any())).thenReturn(null);
        assertThrows(BizException.class, () -> create(actor, "回滚样本"));
        assertEquals(
                0,
                db.queryForObject(
                        "select count(*) from project.revision where op_id=?",
                        Integer.class,
                        operation));
        when(audit.log(any())).thenReturn(UUID.randomUUID());
        assertNotNull(create(actor, "同号修复后重新办理"));
    }
}
