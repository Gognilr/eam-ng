package com.plant.eam.pm.scenario;

import static org.assertj.core.api.Assertions.*;

import com.plant.eam.inspection.api.ConditionSeries.*;
import com.plant.eam.pm.domain.ForecastMath;
import com.plant.eam.pm.domain.ForecastMath.*;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import java.util.function.IntUnaryOperator;
import org.junit.jupiter.api.*;

class AC_PM_014_ForecastTest {
    static final Instant NOW = Instant.parse("2026-09-01T00:00:00Z");
    static final Settings SETTINGS = new Settings(90, 8, 30);
    static final Key KEY =
            new Key(
                    UUID.randomUUID(),
                    UUID.randomUUID(),
                    UUID.randomUUID(),
                    1,
                    "BEARING",
                    "DE",
                    "C");

    static Trace line(int count, IntUnaryOperator fn) {
        var samples = new ArrayList<Sample>();
        for (int i = 1 - count; i <= 0; i++) {
            Instant at = NOW.plusSeconds(i * 5L * 86400);
            samples.add(
                    new Sample(
                            UUID.randomUUID(),
                            UUID.randomUUID(),
                            null,
                            at,
                            at,
                            BigDecimal.valueOf(fn.applyAsInt(i))));
        }
        return new Trace(
                KEY,
                UUID.randomUUID(),
                UUID.randomUUID(),
                "MECH",
                "PRODUCTION",
                UUID.randomUUID(),
                "泵轴承温度",
                BigDecimal.ZERO,
                BigDecimal.valueOf(100),
                List.copyOf(samples));
    }

    @Test
    @DisplayName("AC-PM-014 同点十二笔上升，预计二十天后触上限，启用验证须另有足月历史")
    void rising() {
        var source = line(12, i -> 80 + 5 * i);
        var estimate = ForecastMath.predict(source, SETTINGS, NOW).orElseThrow();
        assertThat(estimate.days()).isCloseTo(20.0, within(0.00001));
        assertThat(estimate.side()).isEqualTo("HIGH");
        assertThat(ForecastMath.trial(source, SETTINGS)).isEmpty();
    }

    @Test
    void limitsOutlierAndFlat() {
        assertThat(ForecastMath.predict(line(7, i -> 80 + 5 * i), SETTINGS, NOW)).isEmpty();
        assertThat(ForecastMath.predict(line(12, i -> 80), SETTINGS, NOW)).isEmpty();
        assertThat(ForecastMath.predict(line(12, i -> 100 + 5 * i), SETTINGS, NOW)).isEmpty();
        assertThat(ForecastMath.predict(line(12, i -> 69 + 5 * i), SETTINGS, NOW)).isEmpty();
        assertThat(
                        ForecastMath.predict(line(12, i -> 70 + 5 * i), SETTINGS, NOW)
                                .orElseThrow()
                                .days())
                .isEqualTo(30);
        assertThat(
                        ForecastMath.predict(
                                        line(12, i -> i == -6 ? 500 : 20 - 5 * i), SETTINGS, NOW)
                                .orElseThrow()
                                .side())
                .isEqualTo("LOW");
        assertThat(ForecastMath.predict(line(12, i -> i % 2 == 0 ? 80 : 90), SETTINGS, NOW))
                .isEmpty();
        assertThat(
                        ForecastMath.predict(
                                line(12, i -> 80 + 5 * i), SETTINGS, NOW.plusSeconds(86400L * 21)))
                .isEmpty();
    }

    @Test
    void heldOutMeasurementsCannotBecomeTrainingData() {
        var miss = ForecastMath.trial(line(22, i -> i < 0 ? 50 : 101), SETTINGS).orElseThrow();
        assertThat(miss.robust().missed()).isEqualTo(1);
        assertThat(miss.simple().missed()).isEqualTo(1);
        var falseAlarm =
                ForecastMath.trial(line(22, i -> i <= -6 ? 110 + 5 * i : 70), SETTINGS)
                        .orElseThrow();
        assertThat(falseAlarm.robust().falseAlarms()).isEqualTo(1);
        assertThat(falseAlarm.simple().falseAlarms()).isEqualTo(1);
    }

    @Test
    void includesSeventyPercentAndRejectsWeakerDirection() {
        var policy = new Settings(90, 5, 90);
        int[] exactly = {70, 85, 80, 75, 90};
        int[] weak = {75, 85, 80, 70, 90};
        assertThat(
                        ForecastMath.predict(line(5, i -> exactly[i + 4]), policy, NOW)
                                .orElseThrow()
                                .consistency())
                .isEqualTo(70);
        assertThat(ForecastMath.predict(line(5, i -> weak[i + 4]), policy, NOW)).isEmpty();
    }
}
