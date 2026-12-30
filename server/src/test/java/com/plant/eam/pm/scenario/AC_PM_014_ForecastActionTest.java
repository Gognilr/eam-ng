package com.plant.eam.pm.scenario;

import static com.plant.eam.pm.scenario.AC_PM_014_ForecastTest.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.plant.eam.asset.api.*;
import com.plant.eam.audit.api.AuditApi;
import com.plant.eam.authz.api.*;
import com.plant.eam.common.api.BizException;
import com.plant.eam.config.api.*;
import com.plant.eam.inspection.api.ConditionSeries;
import com.plant.eam.inspection.api.ConditionSeries.*;
import com.plant.eam.maint.api.*;
import com.plant.eam.pm.api.PmModel.Work;
import com.plant.eam.pm.app.*;
import com.plant.eam.pm.app.ForecastDesk.*;
import com.plant.eam.support.*;
import java.math.BigDecimal;
import java.time.ZoneOffset;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.mockito.AdditionalAnswers;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

/** 隔离原件、身份、时钟和通知。预警、历史、待办、回执及事务使用数据库。 */
@DemoIntegrationTest
class AC_PM_014_ForecastActionTest extends PostgresTestSupport {
    @Autowired PmStore real;
    @Autowired JdbcTemplate db;
    @Autowired ObjectMapper json;
    @Autowired PlatformTransactionManager manager;
    TransactionTemplate tx;
    final UUID actor = UUID.randomUUID();
    final ForecastAccess access = mock(ForecastAccess.class);
    final ForecastPeople people = mock(ForecastPeople.class);
    final ForecastValidation validation = mock(ForecastValidation.class);
    final MaintenanceOrderApi orders = mock(MaintenanceOrderApi.class);
    final FeatureFlagApi flags = mock(FeatureFlagApi.class);
    ForecastDesk desk;
    ForecastLedger ledger;
    UUID id;
    Trace trace;

    @BeforeEach
    void setup() {
        tx = new TransactionTemplate(manager);
        var equipment = UUID.randomUUID();
        var base = line(12, i -> 80 + 5 * i);
        trace =
                new Trace(
                        new Key(
                                equipment,
                                UUID.randomUUID(),
                                UUID.randomUUID(),
                                1,
                                "TEST",
                                "LEFT",
                                "C"),
                        base.owner(),
                        base.unitId(),
                        base.specialty(),
                        base.domain(),
                        base.location(),
                        base.title(),
                        base.low(),
                        base.high(),
                        base.samples());
        var store = mock(PmStore.class, AdditionalAnswers.delegatesTo(real));
        doReturn(actor).when(store).require(anyString());
        doReturn(NOW.atOffset(ZoneOffset.UTC)).when(store).now();
        doNothing().when(store).guard(any(), anyBoolean());
        doNothing().when(store).notice(any(), anyString(), anyString(), anyString(), any());
        var source = mock(ConditionSeries.class);
        var assets = mock(AssetReferenceLockApi.class);
        var scope = mock(DataScopeChecker.class);
        var rights = mock(PermissionApi.class);
        var numbers = mock(NumberingApi.class);
        var generation = mock(OrderGeneration.class);
        ForecastTaskFixture.configure(generation);
        var equipmentRef =
                new EquipmentRef(
                        equipment,
                        "TEST",
                        "模拟泵",
                        "A",
                        trace.location(),
                        UUID.randomUUID(),
                        trace.specialty(),
                        trace.domain(),
                        trace.owner(),
                        trace.unitId(),
                        "RUNNING",
                        "NORMAL",
                        "B",
                        false,
                        false,
                        1,
                        List.of());
        when(assets.lockEquipment(equipment)).thenReturn(equipmentRef);
        when(source.series(eq(equipment), any(), any())).thenReturn(List.of(trace));
        when(numbers.next(eq("PM_BACKLOG"), anyMap())).thenReturn("TEST-" + equipment);
        when(access.visible(any(), any(), anyBoolean())).thenReturn(true);
        when(access.actions(any(), any())).thenReturn(List.of("backlog", "order", "dismiss"));
        when(scope.canRead(anyString(), any())).thenReturn(true);
        when(rights.has(eq(actor), anyString())).thenReturn(true);
        when(flags.enabled(ForecastValidation.FLAG)).thenReturn(true);
        when(validation.active()).thenReturn(true);
        when(validation.settings()).thenReturn(SETTINGS);
        ledger = new ForecastLedger(db, json, store, people, mockAudit());
        var pool = new ShutdownBacklog(store, assets, numbers, scope, rights);
        desk =
                new ForecastDesk(
                        store,
                        access,
                        ledger,
                        source,
                        flags,
                        validation,
                        pool,
                        generation,
                        mock(Procedures.class),
                        orders,
                        assets,
                        scope,
                        rights,
                        db);
        id =
                tx.execute(
                        status -> {
                            ledger.refresh(trace, SETTINGS, NOW);
                            ledger.refresh(trace, SETTINGS, NOW);
                            return ledger.list(equipment).getFirst().id();
                        });
        verify(people, times(1)).notifyRaised(eq(id), eq(trace));
    }

    private AuditApi mockAudit() {
        return command -> UUID.randomUUID();
    }

    private ForecastCommand command(String stop) {
        return new ForecastCommand(
                UUID.randomUUID(),
                0,
                null,
                new Work(
                        "轴承复查",
                        "ITEM",
                        stop,
                        BigDecimal.ONE,
                        BigDecimal.ZERO,
                        List.of(),
                        List.of()),
                "NORMAL");
    }

    private ForecastDetail act(String action, ForecastCommand input) {
        return tx.execute(status -> desk.handle(id, action, input));
    }

    @Test
    @DisplayName("AC-PM-014 预警转入 PREDICTIVE，重复回执复用原待办，异内容拒绝")
    void predictive() {
        var cmd = command("UNIT");
        var first = act("backlog", cmd).current();
        assertThat(first.status()).isEqualTo("CONVERTED");
        assertThat(real.raw("BACKLOG", first.resultId(), false).key())
                .isEqualTo("PREDICTIVE/" + id);
        assertThat(act("backlog", cmd).current().resultId()).isEqualTo(first.resultId());
        assertThatThrownBy(
                        () ->
                                act(
                                        "dismiss",
                                        new ForecastCommand(cmd.operation(), 0, "异内容", null, null)))
                .isInstanceOf(BizException.class);
        assertThat(ledger.history(id)).hasSize(2);
    }

    @Test
    void orderUsesOriginal() {
        var order = UUID.randomUUID();
        when(orders.createAndSubmit(any()))
                .thenReturn(new WorkOrderApi.Result(order, "TEST", 1, "SUBMITTED"));
        var result = act("order", command(null));
        assertThat(result.current().resultId()).isEqualTo(order);
        verify(orders)
                .createAndSubmit(
                        argThat(
                                p ->
                                        "PM".equals(p.type())
                                                && actor.equals(p.creator())
                                                && p.tasks().getFirst().source().equals(id)
                                                && p.equipment().equals(trace.key().equipment())));
    }

    @Test
    void revokedAfterWriteRollsBackEverything() {
        when(access.actions(eq(id), any())).thenReturn(List.of("backlog"), List.of());
        var cmd = command("UNIT");
        assertThatThrownBy(() -> act("backlog", cmd)).isInstanceOf(BizException.class);
        assertThat(ledger.get(id, false).status()).isEqualTo("OPEN");
        assertThat(real.find("BACKLOG", "PREDICTIVE/" + id)).isEmpty();
        assertThat(ledger.history(id)).hasSize(1);
        assertThat(
                        db.queryForList(
                                "select op_id from pm.receipt where op_id=?",
                                UUID.class,
                                cmd.operation()))
                .isEmpty();
    }

    @Test
    void disabledAndOutside() {
        when(validation.active()).thenReturn(false);
        when(flags.enabled(ForecastValidation.FLAG)).thenReturn(false);
        assertThat(desk.detail(id).availableActions()).isEmpty();
        assertThatThrownBy(() -> act("backlog", command("UNIT"))).isInstanceOf(BizException.class);
        when(access.visible(eq(id), any(), eq(false))).thenReturn(false);
        assertThatThrownBy(() -> desk.detail(id))
                .isInstanceOfSatisfying(
                        BizException.class, ex -> assertThat(ex.status().value()).isEqualTo(404));
    }

    @Test
    void concurrentProcessing() throws Exception {
        var gate = new CyclicBarrier(2);
        Callable<Boolean> action =
                () -> {
                    gate.await(10, TimeUnit.SECONDS);
                    try {
                        act(
                                "dismiss",
                                new ForecastCommand(UUID.randomUUID(), 0, "已复查", null, null));
                        return true;
                    } catch (BizException stale) {
                        return false;
                    }
                };
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var a = executor.submit(action);
            var b = executor.submit(action);
            assertThat(List.of(a.get(30, TimeUnit.SECONDS), b.get(30, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(true, false);
        }
        assertThat(ledger.history(id)).hasSize(2);
        assertThat(ledger.get(id, false).reason()).isEqualTo("已复查");
    }
}
