package com.plant.eam.inspection.scenario;

import static com.plant.eam.inspection.domain.AnomalyRules.*;
import static org.assertj.core.api.Assertions.*;

import com.plant.eam.common.api.BizException;
import java.time.OffsetDateTime;
import org.junit.jupiter.api.*;

@DisplayName("AC-INSP-011 仅当前有效单一来源允许自动销除或回待办")
class AC_INSP_011_HandlingTest {
    @Test
    void singleBranch() {
        assertThat(response("WO", "CLOSED", false)).isEqualTo("ELIMINATED");
        assertThat(response("WO", "REJECTED", false)).isEqualTo("PENDING");
        assertThat(response("WO", "VOIDED", false)).isEqualTo("PENDING");
        assertThat(response("HAZARD", "CLOSED", false)).isEqualTo("ELIMINATED");
        assertThat(response("HAZARD", "RECTIFIED", false)).isNull();
        assertThat(response("WO", "CLOSED", true)).isNull();
        assertThat(response("WO", "REJECTED", true)).isNull();
        assertThat(response("HAZARD", "CLOSED", true)).isNull();
    }

    @Test
    void constraints() {
        var now = OffsetDateTime.parse("2026-01-01T08:00:00+08:00");
        assertThatThrownBy(() -> transition("PENDING", "onsite-fixed", "已拧紧", false, null, now))
                .isInstanceOf(BizException.class);
        assertThatThrownBy(() -> transition("PENDING", "onsite-fixed", " ", true, null, now))
                .isInstanceOf(BizException.class);
        assertThatThrownBy(() -> transition("OBSERVING", "invalidate", " ", false, null, now))
                .isInstanceOf(BizException.class);
        assertThatThrownBy(() -> transition("PENDING", "observe", null, false, now, now))
                .isInstanceOf(BizException.class);
        assertThat(transition("PENDING", "observe", null, false, now.plusHours(1), now))
                .isEqualTo("OBSERVING");
        assertThat(transition("OBSERVING", "recheck-ok", null, false, null, now))
                .isEqualTo("CLOSED");
        assertThatThrownBy(
                        () -> transition("CLOSED", "observe", null, false, now.plusHours(1), now))
                .isInstanceOf(BizException.class);
    }
}
