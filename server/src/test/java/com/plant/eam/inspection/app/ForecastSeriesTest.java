package com.plant.eam.inspection.app;

import static org.assertj.core.api.Assertions.*;

import com.plant.eam.inspection.api.ConditionSeries.Sample;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.*;

class ForecastSeriesTest {
    @Test
    void samePointCareAndTaskButNotDuplicateOrEarlierReadings() {
        var start = Instant.parse("2026-08-01T01:00:00Z");
        var points = new ArrayList<Sample>();
        var task =
                new Sample(
                        UUID.randomUUID(), UUID.randomUUID(), null, start, start, BigDecimal.ONE);
        var care =
                new Sample(
                        UUID.randomUUID(),
                        null,
                        UUID.randomUUID(),
                        start.plusSeconds(30),
                        start.plusSeconds(30),
                        BigDecimal.TEN);
        points.add(task);
        points.add(care);
        assertThat(ForecastSeries.continuous(points)).containsExactly(task, care);
        points.add(
                new Sample(
                        UUID.randomUUID(), null, UUID.randomUUID(), start, start, BigDecimal.ZERO));
        assertThat(ForecastSeries.continuous(points)).containsExactly(care);
        points.add(care);
        assertThat(ForecastSeries.continuous(points)).isEmpty();
    }
}
