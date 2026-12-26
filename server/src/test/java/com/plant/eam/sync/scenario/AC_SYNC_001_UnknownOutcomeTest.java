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
import com.plant.eam.sync.app.SyncContracts.PushCommand;
import com.plant.eam.sync.app.SyncOperationTestSupport;
import com.plant.eam.sync.app.SyncService;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

@DemoIntegrationTest
@DisplayName("AC-SYNC-001 同步单项重试事务")
class AC_SYNC_001_UnknownOutcomeTest extends SyncOperationTestSupport {

    @Autowired private SyncService service;

    @MockitoBean private MobileIdentityApi identity;

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(
            strings = {"NULL_DECISION", "NULL_STATUS", "INTERRUPTED"})
    @DisplayName("Q-633 有事务外痕迹时保留待核，同号不能重复执行业务")
    void unknownOutcome(String sample) throws Exception {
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
        var externalMarker = new java.util.concurrent.atomic.AtomicInteger();
        jdbcTemplate.execute("create table if not exists retry_effect (op_id uuid primary key)");
        when(handler.apply(any(), any(), anyBoolean()))
                .thenAnswer(
                        call -> {
                            SyncOperationHandler.Operation op = call.getArgument(1);
                            jdbcTemplate.update(
                                    "insert into retry_effect (op_id) values (?)", op.opId());
                            if (op.opId().equals(first.opId())) {
                                externalMarker.incrementAndGet();
                                if (sample.equals("INTERRUPTED"))
                                    throw new IllegalStateException("虚构中断");
                                return sample.equals("NULL_DECISION")
                                        ? null
                                        : new Decision(null, null, null);
                            }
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
            String receipt = "none", again = "none";
            try {
                var result = service.push(new PushCommand(List.of(second, first))).results();
                receipt = result.getFirst().status() + "/" + result.getFirst().code();
            } catch (RuntimeException ex) {
                receipt = "throws " + ex.getClass().getSimpleName();
            }
            var firstRows =
                    jdbcTemplate.queryForList(
                            "select status from sys.syn_op_log where op_id=?",
                            String.class,
                            first.opId());
            int rolled =
                    jdbcTemplate.queryForObject(
                            "select count(*) from retry_effect where op_id=?",
                            Integer.class,
                            first.opId());
            int later =
                    jdbcTemplate.queryForObject(
                            "select count(*) from retry_effect where op_id=?",
                            Integer.class,
                            second.opId());
            try {
                var r = service.push(new PushCommand(List.of(first))).results().getFirst();
                again = r.status() + "/" + r.originalStatus();
            } catch (RuntimeException ex) {
                again = "throws " + ex.getClass().getSimpleName();
            }
            System.out.println(
                    "R07A02 "
                            + sample
                            + " first="
                            + receipt
                            + " finals="
                            + firstRows
                            + " firstDb="
                            + rolled
                            + " secondDb="
                            + later
                            + " replay="
                            + again
                            + " marker="
                            + externalMarker.get());
            assertThat(rolled).isZero();
            assertThat(firstRows).as("待核不得伪造终态").isEmpty();
            assertThat(externalMarker.get()).as("不能重做未知项").isEqualTo(1);
            assertThat(later).as("独立后项可提交").isEqualTo(1);
            assertThat(receipt).startsWith("PENDING_REVIEW/");
            assertThat(again).startsWith("PENDING_REVIEW/");
            var dependent = operation(3);
            when(handler.prerequisiteOperationIds(any()))
                    .thenReturn(java.util.Set.of(first.opId()));
            assertThat(
                            service.push(new PushCommand(List.of(dependent)))
                                    .results()
                                    .getFirst()
                                    .status())
                    .isEqualTo("RETRY");
            assertThat(
                            jdbcTemplate.queryForObject(
                                    "select count(*) from retry_effect where op_id=?",
                                    Integer.class,
                                    dependent.opId()))
                    .isZero();
            when(handler.prerequisiteOperationIds(any())).thenReturn(java.util.Set.of());
            SecurityContextHolder.clearContext();
            assertThat(
                            jdbcTemplate.queryForObject(
                                    "select count(*) from sys.auth_permission where code in ('sync:review:propose','sync:review:confirm') and deprecated=false",
                                    Integer.class))
                    .isEqualTo(2);
            var staff = createDemoUsers();
            for (var uid :
                    List.of(staff.authorUserId(), staff.approverUserId(), users.authorUserId())) {
                grantUserPermission(uid, "sync:review:propose");
                grantUserPermission(uid, "sync:review:confirm");
            }
            var proposer = login(staff.authorUsername(), staff.authorPassword());
            var reviewer = login(staff.approverUsername(), staff.approverPassword());
            var owner = login(users.authorUsername(), users.authorPassword());
            UUID attempt =
                    jdbcTemplate.queryForObject(
                            "select id from sys.syn_op_attempt where op_id=?",
                            UUID.class,
                            first.opId());
            String propose = "/api/v1/sync/reviews/" + attempt + "/actions/propose";
            String confirm = "/api/v1/sync/reviews/" + attempt + "/actions/confirm";
            String outcome =
                    sample.equals("NULL_STATUS")
                            ? "RETRY"
                            : sample.equals("INTERRUPTED") ? "REJECTED" : "APPLIED";
            review(proposer, propose, 0, outcome, 404);
            when(handler.mayReview(any(), any(), any())).thenReturn(true);
            review(owner, propose, 0, outcome, 404);
            var rows =
                    mockMvc.perform(
                                    org.springframework.test.web.servlet.request
                                            .MockMvcRequestBuilders.get("/api/v1/sync/reviews")
                                            .session(proposer)
                                            .param("opId", first.opId().toString()))
                            .andReturn()
                            .getResponse();
            assertThat(rows.getStatus()).isEqualTo(200);
            assertThat(rows.getContentAsString())
                    .contains(attempt.toString(), "propose")
                    .doesNotContain("request_sha256", "payload");
            review(proposer, propose, 0, outcome, 200);
            review(proposer, confirm, 1, outcome, 404);
            review(reviewer, confirm, 0, outcome, 409);
            review(reviewer, confirm, 1, outcome.equals("REJECTED") ? "APPLIED" : "REJECTED", 409);
            if (sample.equals("INTERRUPTED")) {
                try (var threads = java.util.concurrent.Executors.newFixedThreadPool(2)) {
                    var start = new java.util.concurrent.CyclicBarrier(2);
                    java.util.concurrent.Callable<Integer> action =
                            () -> {
                                start.await(10, java.util.concurrent.TimeUnit.SECONDS);
                                return reviewStatus(reviewer, confirm, 1, outcome);
                            };
                    var a = threads.submit(action);
                    var b = threads.submit(action);
                    assertThat(List.of(a.get(), b.get()))
                            .containsOnlyOnce(200)
                            .allMatch(c -> c == 200 || c == 404 || c == 409);
                }
            } else review(reviewer, confirm, 1, outcome, 200);
            review(reviewer, confirm, 1, outcome, 404);
            assertThat(
                            jdbcTemplate.queryForObject(
                                    "select count(*) from sys.syn_op_review where attempt_id=?",
                                    Integer.class,
                                    attempt))
                    .isEqualTo(2);
            SecurityContextHolder.setContext(context);
            var resumed = service.push(new PushCommand(List.of(first))).results().getFirst();
            if (outcome.equals("RETRY")) {
                assertThat(resumed.status()).isEqualTo("PENDING_REVIEW");
                assertThat(externalMarker.get()).isEqualTo(2);
                review(proposer, propose, 0, outcome, 404);
            } else {
                assertThat(resumed.originalStatus()).isEqualTo(outcome);
                assertThat(externalMarker.get()).isOne();
            }
        } finally {
            SecurityContextHolder.setContext(previous);
        }
    }

    private void review(
            org.springframework.mock.web.MockHttpSession session,
            String url,
            int version,
            String decision,
            int code)
            throws Exception {
        assertThat(reviewStatus(session, url, version, decision)).isEqualTo(code);
    }

    private int reviewStatus(
            org.springframework.mock.web.MockHttpSession session,
            String url,
            int version,
            String decision)
            throws Exception {
        var request =
                org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(url)
                        .session(session)
                        .with(
                                org.springframework.security.test.web.servlet.request
                                        .SecurityMockMvcRequestPostProcessors.csrf())
                        .contentType("application/json")
                        .content(
                                objectMapper.writeValueAsString(
                                        java.util.Map.of(
                                                "version",
                                                version,
                                                "decision",
                                                decision,
                                                "evidence",
                                                "虚构核对依据")));
        var login =
                (org.springframework.security.core.context.SecurityContext)
                        session.getAttribute("SPRING_SECURITY_CONTEXT");
        assertThat(
                        login.getAuthentication().getAuthorities().stream()
                                .map(a -> a.getAuthority())
                                .toList())
                .contains("sync:review:propose", "sync:review:confirm");
        return mockMvc.perform(request).andReturn().getResponse().getStatus();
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
