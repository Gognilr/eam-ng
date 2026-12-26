package com.plant.eam.sync.scenario;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.plant.eam.common.api.BizException;
import com.plant.eam.common.module.SyncOperationHandler;
import com.plant.eam.common.module.SyncOperationHandler.*;
import com.plant.eam.common.security.UserPrincipal;
import com.plant.eam.iam.api.MobileIdentityApi;
import com.plant.eam.iam.api.MobileIdentityApi.MobileTerminal;
import com.plant.eam.support.*;
import com.plant.eam.sync.app.SyncContracts.*;
import com.plant.eam.sync.app.SyncOperationFailureRecorder;
import com.plant.eam.sync.app.SyncOperationTestSupport;
import com.plant.eam.sync.app.SyncService;
import com.plant.eam.sync.domain.SyncErrors;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.*;
import org.junit.jupiter.params.provider.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

@DemoIntegrationTest
@DisplayName("AC-SYNC-001 Q-600 原结果重放")
class AC_SYNC_001_ReceiptScopeTest extends SyncOperationTestSupport {
    @Autowired SyncService sync;

    UserPrincipal principal;
    @Autowired JdbcTemplate jdbc;

    @Autowired SyncOperationFailureRecorder recorder;

    @MockitoBean MobileIdentityApi identity;
    SyncOperationHandler handler;
    MobileTerminal terminal;
    OperationCommand cmd;
    String hash;

    @BeforeEach
    void setup() {
        terminal =
                new MobileTerminal(
                        registerActiveSharedTerminal(),
                        "test",
                        "EX_PAD",
                        "SHARED",
                        UUID.randomUUID(),
                        null,
                        "ACTIVE");
        cmd =
                new OperationCommand(
                        UUID.randomUUID(),
                        1,
                        "demo.test",
                        UUID.randomUUID(),
                        null,
                        List.of(),
                        OffsetDateTime.now(clock));
        var users = createDemoUsers();
        principal =
                new UserPrincipal(
                        users.authorUserId(),
                        UUID.randomUUID(),
                        users.authorOrgId(),
                        "fiction",
                        false,
                        1,
                        List.of(),
                        terminal.deviceId(),
                        "QR_PIN",
                        "EX_PAD",
                        "SHARED");
        hash = digest(cmd);
        when(identity.currentTerminal()).thenReturn(terminal);
        handler = mock(SyncOperationHandler.class);
        when(identity.currentUserWithinTerminalScope()).thenReturn(true);
        bindHandler(handler);
        when(handler.validateScope(any(), any())).thenReturn(new ScopeDecision(true, null, null));
    }

    OperationResult push(String digest) {
        var p = principal;
        SecurityContextHolder.getContext()
                .setAuthentication(new UsernamePasswordAuthenticationToken(p, null, List.of()));
        try {
            return digest.equals(hash)
                    ? sync.push(new PushCommand(List.of(cmd))).results().getFirst()
                    : sync.push(
                                    new PushCommand(
                                            List.of(
                                                    new OperationCommand(
                                                            cmd.opId(),
                                                            1,
                                                            "demo.test",
                                                            cmd.entityId(),
                                                            objectMapper
                                                                    .createObjectNode()
                                                                    .put("value", 1),
                                                            List.of(),
                                                            cmd.deviceTime()))))
                            .results()
                            .getFirst();
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    int count() {
        return jdbc.queryForObject(
                "select count(*) from sys.syn_op_log where op_id=?", Integer.class, cmd.opId());
    }

    @ParameterizedTest
    @CsvSource({"APPLIED,P", "REJECTED,P", "APPLIED,F", "REJECTED,F"})
    void replay(Decision.Status status, String path) {
        when(handler.apply(any(), any(), anyBoolean()))
                .thenReturn(new Decision(status, null, null));
        assertThat(push(hash).status()).isEqualTo(status.name());
        var result = path.equals("P") ? push(hash) : record();
        assertThat(count()).isOne();
        verify(handler).apply(any(), any(), anyBoolean());
        assertThat(
                        jdbc.queryForObject(
                                "select status from sys.syn_op_log where op_id=?",
                                String.class,
                                cmd.opId()))
                .isEqualTo(status.name());

        assertThat(result.status()).isEqualTo("DUPLICATE");
        assertThat(result.originalStatus()).isEqualTo(status.name());
    }

    @Test
    void race() throws Exception {
        when(handler.apply(any(), any(), anyBoolean()))
                .thenReturn(new Decision(Decision.Status.APPLIED, null, null));
        var barrier = new CyclicBarrier(2);
        try (var es = Executors.newFixedThreadPool(2)) {
            Callable<String> call =
                    () -> {
                        barrier.await(5, TimeUnit.SECONDS);
                        return push(hash).status();
                    };
            var a = es.submit(call);
            var b = es.submit(call);
            assertThat(List.of(a.get(10, TimeUnit.SECONDS), b.get(10, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder("APPLIED", "DUPLICATE");
        }
        assertThat(push("b".repeat(64)).status()).isEqualTo("REJECTED");
        assertThat(count()).isOne();
        verify(handler).apply(any(), any(), anyBoolean());
    }

    OperationResult record() {
        SecurityContextHolder.getContext()
                .setAuthentication(
                        new UsernamePasswordAuthenticationToken(principal, null, List.of()));
        try {
            return recorder.recordFailure(
                    cmd, terminal, hash, 5, new BizException(SyncErrors.DEVICE_SCOPE_UNAVAILABLE));
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    @Test
    void differentUser() {
        when(handler.apply(any(), any(), anyBoolean()))
                .thenReturn(new Decision(Decision.Status.REJECTED, "TEST", "fixture-detail"));
        push(hash);
        var next = createDemoUsers();
        principal =
                new UserPrincipal(
                        next.authorUserId(),
                        UUID.randomUUID(),
                        next.authorOrgId(),
                        "fiction",
                        false,
                        1,
                        List.of(),
                        terminal.deviceId(),
                        "QR_PIN",
                        "EX_PAD",
                        "SHARED");
        for (var res : List.of(push(hash), record())) {
            assertThat(res.message()).isNull();
            assertThat(res.originalStatus()).isNull();
        }
        verify(handler).apply(any(), any(), anyBoolean());
    }

    @Test
    void revokedObject() {
        when(handler.apply(any(), any(), anyBoolean()))
                .thenReturn(new Decision(Decision.Status.REJECTED, "TEST", "fixture-detail"));
        push(hash);
        when(handler.validateScope(any(), any())).thenReturn(new ScopeDecision(false, null, null));
        for (var res : List.of(push(hash), record())) {
            assertThat(res.code()).isNull();
            assertThat(res.message()).isNull();
            assertThat(res.originalStatus()).isNull();
        }
    }

    @Test
    void revoked() {
        when(handler.apply(any(), any(), anyBoolean()))
                .thenReturn(new Decision(Decision.Status.REJECTED, "TEST", "fixture-detail"));
        assertThat(push(hash).status()).isEqualTo("REJECTED");
        when(identity.currentUserWithinTerminalScope()).thenReturn(false);
        var res = push(hash);
        assertThat(count()).isOne();
        assertThat(res.message()).isNotEqualTo("fixture-detail");
    }

    private UUID registerActiveSharedTerminal() {
        UUID ownerOrgId = UUID.randomUUID();
        String typeCode = "T" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        String unitCode = "U" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        jdbc.update(
                "insert into sys.org_type (id, code, name) values (?, ?, ?)",
                UUID.randomUUID(),
                typeCode,
                typeCode);
        jdbc.update(
                "insert into sys.org_unit (id, parent_id, path, depth, code, name, type_code, status) values (?, null, ?, 1, ?, ?, ?, 'ACTIVE')",
                ownerOrgId,
                "/" + ownerOrgId + "/",
                unitCode,
                unitCode,
                typeCode);
        UUID deviceId = UUID.randomUUID();
        jdbc.update(
                "insert into sys.iam_device (id, device_no, name, device_kind, mode, owner_org_id, status) values (?, ?, ?, 'EX_PAD', 'SHARED', ?, 'ACTIVE')",
                deviceId,
                "TERM-" + deviceId.toString().substring(0, 8),
                "WP-1.15 idempotency test terminal",
                ownerOrgId);
        return deviceId;
    }
}
