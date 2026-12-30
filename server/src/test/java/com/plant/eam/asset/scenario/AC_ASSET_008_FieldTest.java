package com.plant.eam.asset.scenario;

import static org.assertj.core.api.Assertions.*;

import com.plant.eam.asset.api.RunEventType;
import com.plant.eam.asset.domain.RuntimeTimeline;
import java.util.*;
import org.junit.jupiter.api.*;

@DisplayName("AC-ASSET-008 连续启动保留冲突原时刻且不多计一段")
class AC_ASSET_008_FieldTest {
    @Test
    void field() {
        var a = java.time.Instant.parse("2026-12-01T00:00:00Z");
        var line =
                RuntimeTimeline.of(
                        List.of(
                                new RuntimeTimeline.Point(RunEventType.START, a),
                                new RuntimeTimeline.Point(RunEventType.START, a.plusSeconds(60))));
        assertThat(line.segments(a, a.plusSeconds(90)).getFirst().conflict())
                .isEqualTo(a.plusSeconds(60));
        assertThat(line.cumulative(a.plusSeconds(90)).micros()).isEqualTo(30000000L);
    }
}
