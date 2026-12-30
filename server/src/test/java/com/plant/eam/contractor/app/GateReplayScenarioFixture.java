package com.plant.eam.contractor.app;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.plant.eam.authz.api.UserScopeApi;
import com.plant.eam.authz.support.AuthzScenarioSupport;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.ScopeFilter;
import com.plant.eam.iam.api.CurrentUser;
import com.plant.eam.iam.api.CurrentUserApi;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;

public abstract class GateReplayScenarioFixture extends AuthzScenarioSupport {
    @Autowired private TransactionTemplate tx;
    @Autowired private Clock clock;
    private final UUID actor = UUID.randomUUID(),
            device = UUID.randomUUID(),
            operation = UUID.randomUUID(),
            target = UUID.randomUUID();
    private final ContractorAccess identity = mock(ContractorAccess.class);
    private final CurrentUserApi current = mock(CurrentUserApi.class);
    private final UserScopeApi scopes = mock(UserScopeApi.class);
    private GateAccess guard;

    @BeforeEach
    protected void fixture() {
        var subject = mock(CurrentUser.class);
        when(subject.deviceId()).thenReturn(device);
        when(current.current()).thenReturn(subject);
        when(identity.actor()).thenReturn(actor);
        when(identity.now()).thenReturn(OffsetDateTime.now(clock));
        guard =
                new GateAccess(
                        authzJdbc, identity, current, scopes, null, objectMapper, null, null);
    }

    private GateForms.GateReceipt record() {
        return tx.execute(
                status -> {
                    var prior = guard.start(operation, "move", "首批六件");
                    return prior != null
                            ? prior
                            : guard.finish(operation, target, "IN_PLANT", "material.out");
                });
    }

    protected final void verifyConcurrent() throws Exception {
        var start = new CountDownLatch(1);
        Callable<GateForms.GateReceipt> task =
                () -> {
                    start.await();
                    return record();
                };
        try (var executor = Executors.newFixedThreadPool(2)) {
            var first = executor.submit(task);
            var second = executor.submit(task);
            start.countDown();
            assertThat(first.get(30, TimeUnit.SECONDS)).isEqualTo(second.get(30, TimeUnit.SECONDS));
        }
        verify(identity, times(1)).log("material.out", target);
        assertThatThrownBy(() -> tx.execute(s -> guard.start(operation, "move", "改为七件")))
                .isInstanceOf(BizException.class);
        when(current.current().deviceId()).thenReturn(UUID.randomUUID());
        assertThatThrownBy(this::record).isInstanceOf(BizException.class);
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from contractor.gate_operation where operation_id=?",
                                Integer.class,
                                operation))
                .isOne();
    }

    protected final void verifyRollback() {
        doThrow(new IllegalStateException()).doNothing().when(identity).log("material.out", target);
        assertThatThrownBy(this::record).isInstanceOf(IllegalStateException.class);
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from contractor.gate_operation where operation_id=?",
                                Integer.class,
                                operation))
                .isZero();
        assertThat(record().id()).isEqualTo(target);
    }

    protected final void verifySeparation() {
        UUID owner = UUID.randomUUID();
        when(scopes.scopeOf(actor, GateAccess.MATERIAL, false))
                .thenReturn(
                        new ScopeFilter(actor, GateAccess.MATERIAL, Set.of(owner), false),
                        new ScopeFilter(actor, GateAccess.MATERIAL, Set.of(), false));
        when(scopes.scopeOf(actor, GateAccess.MATERIAL, true))
                .thenReturn(new ScopeFilter(actor, GateAccess.MATERIAL, Set.of(), false));
        assertThat(guard.allows(GateAccess.MATERIAL, target, owner, "S-A", false)).isTrue();
        assertThat(guard.allows(GateAccess.MATERIAL, target, owner, "S-A", true)).isFalse();
        assertThat(guard.allows(GateAccess.MATERIAL, target, owner, "S-A", false)).isFalse();
    }
}
