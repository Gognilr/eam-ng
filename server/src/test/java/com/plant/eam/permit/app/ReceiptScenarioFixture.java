package com.plant.eam.permit.app;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.plant.eam.audit.api.*;
import com.plant.eam.authz.support.AuthzScenarioSupport;
import com.plant.eam.common.api.BizException;
import com.plant.eam.iam.api.CurrentUser;
import com.plant.eam.permit.api.PermitModel.*;
import com.plant.eam.specialty.api.EnergyApi;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;

public abstract class ReceiptScenarioFixture extends AuthzScenarioSupport {
    @Autowired TransactionTemplate tx;
    @Autowired EnergyApi energy;
    @Autowired Clock clock;
    private final AuditApi audit = mock(AuditApi.class);
    private final PermitSigning signing = mock(PermitSigning.class);
    private final CurrentUser actor = mock(CurrentUser.class);
    private final UUID id = UUID.randomUUID(),
            op = UUID.randomUUID(),
            user = UUID.randomUUID(),
            device = UUID.randomUUID();
    private PermitStore store;
    private PermitInput input;

    @BeforeEach
    protected void setup() {
        when(actor.id()).thenReturn(user);
        when(actor.deviceId()).thenReturn(device);
        when(actor.personId()).thenReturn(UUID.randomUUID());
        when(audit.log(any())).thenReturn(UUID.randomUUID());
        store =
                spy(
                        new PermitStore(
                                authzJdbc,
                                objectMapper,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                clock,
                                null,
                                audit,
                                signing,
                                null,
                                null));
        doReturn(actor).when(store).view();
        var ticket = new PermitFile();
        ticket.id = id;
        ticket.status = "ACTIVE";
        ticket.deadline = clock.instant().plusSeconds(3600);
        input =
                new PermitInput(
                        op,
                        0,
                        "",
                        "虚构险情，撤离",
                        "STOP",
                        null,
                        null,
                        null,
                        clock.instant(),
                        null,
                        List.of(),
                        null,
                        null,
                        null,
                        null,
                        false,
                        null);
        authzJdbc.update(
                """
            insert into permit.permit(id,owner_org_id,specialty_code,domain_code,location_id,equipment_id,
                order_id,doc_no,status,deadline,payload,mode)
            values(?,uuidv7(),'S-A','D-A',uuidv7(),uuidv7(),uuidv7(),?,'ACTIVE',?,?::jsonb,'INTERNAL')
            """,
                id,
                "DEMO-" + id,
                store.time(ticket.deadline),
                store.encode(ticket));
        when(signing.canRead(user, id)).thenReturn(true);
    }

    private UUID stop() {
        return tx.execute(
                status -> {
                    energy.serialize();
                    var prior = store.replay(op, "stop", input);
                    if (prior != null) return prior;
                    var f = store.load(id, false);
                    PermitFlow.pause(f, clock.instant());
                    store.save(
                            f,
                            new PermitLog(
                                    op,
                                    "stop",
                                    user,
                                    actor.personId(),
                                    null,
                                    clock.instant(),
                                    null,
                                    null,
                                    input,
                                    0,
                                    "STOP"),
                            store.tree(input),
                            actor);
                    return f.id;
                });
    }

    protected final void verifyReplay() throws Exception {
        var start = new CountDownLatch(1);
        Callable<UUID> job =
                () -> {
                    start.await();
                    return stop();
                };
        try (var pool = Executors.newFixedThreadPool(2)) {
            var first = pool.submit(job);
            var second = pool.submit(job);
            start.countDown();
            assertThat(first.get(30, TimeUnit.SECONDS)).isEqualTo(id);
            assertThat(second.get(30, TimeUnit.SECONDS)).isEqualTo(id);
        }
        assertThat(store.load(id, false).history).hasSize(1);
        verify(audit, times(1)).log(any());
        assertThatThrownBy(() -> store.replay(op, "stop", "新载荷")).isInstanceOf(BizException.class);
        when(actor.deviceId()).thenReturn(UUID.randomUUID());
        assertThatThrownBy(this::stop).isInstanceOf(BizException.class);
    }

    protected final void verifyRollback() {
        doThrow(new IllegalStateException()).doReturn(UUID.randomUUID()).when(audit).log(any());
        assertThatThrownBy(this::stop).isInstanceOf(IllegalStateException.class);
        assertThat(store.load(id, false).status).isEqualTo("ACTIVE");
        assertThat(store.replay(op, "stop", input)).isNull();
        assertThat(stop()).isEqualTo(id);
        assertThat(store.load(id, false).status).isEqualTo("PAUSED");
    }

    protected final void verifyHidden() {
        when(signing.canRead(user, id)).thenReturn(false);
        assertThatThrownBy(() -> store.load(id, false))
                .isInstanceOfSatisfying(
                        BizException.class,
                        error -> assertThat(error.status().value()).isEqualTo(404));
    }
}
