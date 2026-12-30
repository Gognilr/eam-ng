package com.plant.eam.inspection.scenario;

import static com.plant.eam.inspection.domain.AnomalyRules.*;
import static org.assertj.core.api.Assertions.*;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;
import org.junit.jupiter.api.*;

@DisplayName("AC-INSP-005 未超限的测点按发生时刻比较，拒绝不连续的趋势")
class AC_INSP_005_TrendTest {
    private Sample sample(int minute, String value) {
        return new Sample(
                OffsetDateTime.parse("2026-01-01T08:00:00+08:00").plusMinutes(minute),
                new BigDecimal(value));
    }

    @Test
    void strictRise() {
        var readings = List.of(sample(4, "4"), sample(3, "3"), sample(2, "2"), sample(1, "1"));
        assertThat(trend(readings, 3, null)).isEqualTo("RISE");
        assertThat(trend(readings.subList(0, 3), 3, null)).isNull();
        assertThat(trend(List.of(sample(2, "2"), sample(1, "2")), 1, null)).isNull();
        assertThat(trend(List.of(sample(1, "2"), sample(1, "1")), 1, BigDecimal.ONE)).isNull();
    }

    @Test
    void strictRate() {
        assertThat(trend(List.of(sample(2, "11"), sample(1, "10")), 3, BigDecimal.TEN)).isNull();
        assertThat(trend(List.of(sample(2, "11.000001"), sample(1, "10")), 3, BigDecimal.TEN))
                .isEqualTo("RATE");
        assertThat(trend(List.of(sample(2, "8"), sample(1, "10")), 3, BigDecimal.TEN))
                .isEqualTo("RATE");
        assertThat(trend(List.of(sample(2, "8"), sample(1, "0")), 3, BigDecimal.TEN)).isNull();
    }
}
