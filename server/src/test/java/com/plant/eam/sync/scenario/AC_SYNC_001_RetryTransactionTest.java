package com.plant.eam.sync.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.plant.eam.common.module.SyncOperationHandler;
import com.plant.eam.common.module.SyncOperationHandler.Decision;
import com.plant.eam.common.module.SyncOperationHandler.ScopeDecision;
import com.plant.eam.common.security.UserPrincipal;
import com.plant.eam.iam.api.MobileIdentityApi;
import com.plant.eam.iam.api.MobileIdentityApi.MobileTerminal;
import com.plant.eam.support.DemoIntegrationTest;
import com.plant.eam.sync.app.SyncContracts.OperationCommand;
import com.plant.eam.sync.app.SyncContracts.OperationResult;
import com.plant.eam.sync.app.SyncContracts.PushCommand;
import com.plant.eam.sync.app.SyncOperationTestSupport;
import com.plant.eam.sync.app.SyncService;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

@DemoIntegrationTest
@DisplayName("AC-SYNC-001 同步单项重试事务")
class AC_SYNC_001_RetryTransactionTest extends SyncOperationTestSupport {

    @Autowired private SyncService service;

    @MockitoBean private MobileIdentityApi identity;

    @Test
    @DisplayName("可重试项回滚业务写入且不占号，同批后项独立完成，同号再传只生效一次")
    void retryRollsBackOnlyItsOwnOperation() {
        var users = createDemoUsers();
        UUID device = UUID.randomUUID();
        jdbcTemplate.update(
                "insert into sys.iam_device (id, device_no, name, device_kind, mode, owner_org_id, status) values (?, ?, ?, 'EX_PAD', 'SHARED', ?, 'ACTIVE')",
                device,
                "TERM-" + device.toString().substring(0, 8),
                "重试测试",
                users.authorOrgId());
        when(identity.currentTerminal())
                .thenReturn(
                        new MobileTerminal(
                                device,
                                "test",
                                "EX_PAD",
                                "SHARED",
                                users.authorOrgId(),
                                null,
                                "ACTIVE"));
        when(identity.currentUserWithinTerminalScope()).thenReturn(true);
        var handler = mock(SyncOperationHandler.class);
        bindHandler(handler);
        when(handler.validateScope(any(), any())).thenReturn(new ScopeDecision(true, null, null));
        var first = operation(1);
        var second = operation(2);
        jdbcTemplate.execute("create table retry_effect (op_id uuid primary key)");
        when(handler.apply(any(), any(), anyBoolean()))
                .thenAnswer(
                        call -> {
                            SyncOperationHandler.Operation op = call.getArgument(1);
                            jdbcTemplate.update(
                                    "insert into retry_effect (op_id) values (?)", op.opId());
                            return new Decision(Decision.Status.RETRY, "TEMP", "稍后重试");
                        })
                .thenAnswer(
                        call -> {
                            SyncOperationHandler.Operation op = call.getArgument(1);
                            jdbcTemplate.update(
                                    "insert into retry_effect (op_id) values (?)", op.opId());
                            return new Decision(Decision.Status.APPLIED, null, null);
                        });
        var principal =
                new UserPrincipal(
                        users.authorUserId(),
                        UUID.randomUUID(),
                        users.authorOrgId(),
                        "test",
                        false,
                        1,
                        List.of(),
                        device,
                        "QR_PIN",
                        "EX_PAD",
                        "SHARED");
        var previous = SecurityContextHolder.getContext();
        var context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(
                new UsernamePasswordAuthenticationToken(principal, null, List.of()));
        SecurityContextHolder.setContext(context);
        try {
            var results = service.push(new PushCommand(List.of(second, first))).results();
            assertThat(results)
                    .containsExactly(
                            new OperationResult(first.opId().toString(), "RETRY", "TEMP", "稍后重试"),
                            new OperationResult(second.opId().toString(), "APPLIED", null, null));
            assertThat(jdbcTemplate.queryForList("select op_id from retry_effect", UUID.class))
                    .containsExactly(second.opId());
            assertThat(
                            jdbcTemplate.queryForObject(
                                    "select count(*) from sys.syn_op_log where op_id = ?",
                                    Integer.class,
                                    first.opId()))
                    .isZero();
            var again = new PushCommand(List.of(first));
            assertThat(service.push(again).results().getFirst().status()).isEqualTo("APPLIED");
            assertThat(service.push(again).results().getFirst().status()).isEqualTo("DUPLICATE");
            assertThat(jdbcTemplate.queryForList("select op_id from retry_effect", UUID.class))
                    .containsExactlyInAnyOrder(first.opId(), second.opId());
            assertThat(
                            jdbcTemplate.queryForObject(
                                    "select count(*) from sys.syn_op_log where op_id in (?, ?) and status = 'APPLIED'",
                                    Integer.class,
                                    first.opId(),
                                    second.opId()))
                    .isEqualTo(2);
        } finally {
            SecurityContextHolder.setContext(previous);
        }
    }

    private OperationCommand operation(long sequence) {
        return new OperationCommand(
                UUID.randomUUID(),
                sequence,
                "demo.test",
                UUID.randomUUID(),
                objectMapper.createObjectNode(),
                List.of(),
                OffsetDateTime.now(clock));
    }
}
