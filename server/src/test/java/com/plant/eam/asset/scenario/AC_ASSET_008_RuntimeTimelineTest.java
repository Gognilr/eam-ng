package com.plant.eam.asset.scenario;

import static com.plant.eam.asset.api.RunEventType.*;
import static org.assertj.core.api.Assertions.*;

import com.plant.eam.asset.domain.RuntimeTimeline;
import com.plant.eam.asset.domain.RuntimeTimeline.Point;
import com.plant.eam.common.api.BizException;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.junit.jupiter.api.*;

@DisplayName("AC-ASSET-008 实物启停按实际时长计量，日月边界与不可信记录")
class AC_ASSET_008_RuntimeTimelineTest {
    private final Instant start = OffsetDateTime.parse("2026-01-31T23:00:00+08:00").toInstant();
    private final Instant midnight = start.plusSeconds(3600);
    private final Instant stop = midnight.plusSeconds(3600);

    @Test
    void dividesAtShanghaiMidnightCountsOnlyRealStartsAndClipsOpenRun() {
        var line = RuntimeTimeline.of(List.of(new Point(START, start), new Point(STOP, stop)));
        var range = line.range(start, stop);
        assertThat(range.total().micros()).isEqualTo(7_200_000_000L);
        assertThat(range.total().starts()).isOne();
        assertThat(range.days())
                .containsOnlyKeys(LocalDate.of(2026, 1, 31), LocalDate.of(2026, 2, 1));
        assertThat(range.days().values())
                .extracting(v -> v.micros())
                .containsExactly(3_600_000_000L, 3_600_000_000L);
        assertThat(range.days().values()).extracting(v -> v.starts()).containsExactly(1, 0);
        assertThat(line.range(midnight, stop).total().starts()).isZero();
        assertThat(line.range(start.minusSeconds(60), start).total().starts()).isZero();
        assertThat(line.runningAt(start)).isTrue();
        assertThat(line.runningAt(stop)).isFalse();
        assertThat(line.cumulative(midnight).hours()).isEqualByComparingTo("1");
        var open = RuntimeTimeline.of(List.of(new Point(START, start)));
        assertThat(open.cumulative(stop.plusSeconds(3600)).hours()).isEqualByComparingTo("3");
        assertThat(open.range(midnight, stop).total().hours()).isEqualByComparingTo("1");
    }

    @Test
    void neverRoundsEachPairAndNeverInventsAStart() {
        var values = new java.util.ArrayList<Point>();
        for (int n = 0; n < 100; n++) {
            var at = start.plusSeconds(n * 20L);
            values.add(new Point(START, at));
            values.add(new Point(STOP, at.plus(10_000_001, ChronoUnit.MICROS)));
        }
        var line = RuntimeTimeline.of(values);
        assertThat(line.cumulative(stop).micros()).isEqualTo(1_000_000_100L);
        assertThat(line.cumulative(stop).starts()).isEqualTo(100);
        assertThat(line.range(start, stop).total()).isEqualTo(line.cumulative(stop));
        var orphan = RuntimeTimeline.of(List.of(new Point(STOP, stop)));
        assertThat(orphan.needsReview()).isTrue();
        assertThat(orphan.cumulative(stop).micros()).isZero();
        var gap =
                RuntimeTimeline.of(
                        List.of(
                                new Point(START, start),
                                new Point(START, midnight),
                                new Point(STOP, stop)));
        assertThat(gap.needsReview()).isTrue();
        assertThat(gap.reviewDays())
                .containsExactlyInAnyOrder(LocalDate.of(2026, 1, 31), LocalDate.of(2026, 2, 1));
        assertThat(orphan.reviewDays()).containsExactly(LocalDate.of(2026, 2, 1));
        assertThat(gap.cumulative(stop).hours()).isEqualByComparingTo("1");
        assertThatThrownBy(() -> line.range(stop, start)).isInstanceOf(BizException.class);
        assertThatThrownBy(
                        () ->
                                RuntimeTimeline.of(
                                        List.of(new Point(START, stop), new Point(STOP, start))))
                .isInstanceOf(BizException.class);
        assertThatThrownBy(
                        () ->
                                RuntimeTimeline.of(
                                        List.of(new Point(START, start), new Point(STOP, start))))
                .isInstanceOf(BizException.class);
    }
}
