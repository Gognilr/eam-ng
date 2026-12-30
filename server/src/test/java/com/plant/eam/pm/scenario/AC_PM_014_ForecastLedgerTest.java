package com.plant.eam.pm.scenario;

import static com.plant.eam.pm.scenario.AC_PM_014_ForecastTest.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.plant.eam.common.api.BizException;
import com.plant.eam.inspection.api.ConditionSeries.Trace;
import com.plant.eam.pm.api.PmModel.*;
import com.plant.eam.pm.app.*;
import com.plant.eam.support.*;
import java.math.BigDecimal;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Transactional;

@DemoIntegrationTest
@Transactional
class AC_PM_014_ForecastLedgerTest extends PostgresTestSupport {
    @Autowired ForecastLedger ledger;
    @Autowired JdbcTemplate db;
    @MockitoBean ForecastPeople people;

    @Test
    @DisplayName("AC-PM-014 预警按实物与测点去重，更新不重发，回落保留原件")
    void deduplicates() {
        var trace = line(12, i -> 80 + 5 * i);
        ledger.refresh(trace, SETTINGS, NOW);
        ledger.refresh(trace, SETTINGS, NOW);
        verify(people, times(1)).notifyRaised(any(), eq(trace));
        var id =
                db.queryForObject(
                        "select id from pm.condition_forecast where equipment_id=?",
                        UUID.class,
                        KEY.equipment());
        assertThat(
                        db.queryForObject(
                                "select version from pm.condition_forecast where id=?",
                                Integer.class,
                                id))
                .isZero();
        var next =
                new Trace(
                        KEY,
                        trace.owner(),
                        trace.unitId(),
                        trace.specialty(),
                        trace.domain(),
                        trace.location(),
                        trace.title(),
                        trace.low(),
                        trace.high(),
                        line(12, i -> 81 + 5 * i).samples());
        ledger.refresh(next, SETTINGS, NOW);
        assertThat(ledger.get(id, false).version()).isEqualTo(1);
        assertThat(ledger.get(id, false).evidence().estimate().days())
                .isCloseTo(19.0, within(0.00001));
        verify(people, times(1)).notifyRaised(any(), any());
        var stable =
                new Trace(
                        KEY,
                        trace.owner(),
                        trace.unitId(),
                        trace.specialty(),
                        trace.domain(),
                        trace.location(),
                        trace.title(),
                        trace.low(),
                        trace.high(),
                        line(12, i -> 70).samples());
        ledger.refresh(stable, SETTINGS, NOW);
        assertThat(
                        db.queryForObject(
                                "select status from pm.condition_forecast where id=?",
                                String.class,
                                id))
                .isEqualTo("RESOLVED");
        assertThat(
                        db.queryForObject(
                                "select count(*) from pm.history where subject=?",
                                Integer.class,
                                id))
                .isEqualTo(3);
    }

    @Test
    @DisplayName("AC-PM-014 加入真实停机待办后，来源为 PREDICTIVE，重复提交不新增")
    void pool(@Autowired ShutdownBacklog pool, @Autowired PmStore store)
            throws java.io.IOException {
        // B05 停机待办用实际编号服务，本事务只装入该规则的发布默认值。
        try (var in = getClass().getResourceAsStream("/db/seed/default/config/number-rules.json")) {
            assertThat(in).isNotNull();
            db.update(
                    """
                    insert into sys.cfg_number_rule(code,name,segments,enabled)
                    select item->>'code',item->>'name',item#>'{content,segments}',(item#>>'{content,enabled}')::boolean
                    from jsonb_array_elements(?::jsonb) item where item->>'code'=?
                    on conflict(code) do nothing
                    """,
                    new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8),
                    "PM_BACKLOG");
        }
        var forecast = UUID.randomUUID();
        var actor = UUID.randomUUID();
        var trace = line(12, i -> 80 + 5 * i);
        var owner = ForecastLedger.owner(trace);
        var cmd =
                new Backlog(
                        KEY.equipment(),
                        new Work(
                                "复核轴承",
                                "ITEM",
                                "UNIT",
                                BigDecimal.ONE,
                                BigDecimal.ZERO,
                                List.of(),
                                List.of()),
                        "NORMAL");
        var first = pool.insert("PREDICTIVE", forecast, cmd, owner, actor);
        assertThat(first.title()).endsWith(" · " + cmd.work().title()).doesNotStartWith(" · ");
        assertThat(pool.insert("PREDICTIVE", forecast, cmd, owner, actor).id())
                .isEqualTo(first.id());
        assertThat(store.raw("BACKLOG", first.id(), false).key())
                .isEqualTo("PREDICTIVE/" + forecast);
        assertThat(first.parent()).isEqualTo(forecast);
        assertThatThrownBy(
                        () ->
                                pool.insert(
                                        "PREDICTIVE",
                                        forecast,
                                        new Backlog(KEY.equipment(), cmd.work(), "CHANGED"),
                                        owner,
                                        actor))
                .isInstanceOf(BizException.class);
    }
}
