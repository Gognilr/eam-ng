package com.plant.eam.inspection.scenario;

import static org.assertj.core.api.Assertions.assertThat;

import com.plant.eam.inspection.domain.AnomalyRules;
import org.junit.jupiter.api.*;

@DisplayName("AC-INSP-011 来源工单回写")
class AC_INSP_011_RepairFeedbackTest {
    @Test
    @DisplayName("AC-INSP-011 只接收原单更新版本，单线关闭消除，驳回重开，双线保留")
    void progress() {
        assertThat(AnomalyRules.newerWorkVersion(3, 2)).isFalse();
        assertThat(AnomalyRules.newerWorkVersion(3, 3)).isFalse();
        assertThat(AnomalyRules.newerWorkVersion(3, 4)).isTrue();
        assertThat(AnomalyRules.response("WO", "CLOSED", false)).isEqualTo("ELIMINATED");
        assertThat(AnomalyRules.response("WO", "REJECTED", false)).isEqualTo("PENDING");
        assertThat(AnomalyRules.response("WO", "CLOSED", true)).isNull();
        assertThat(AnomalyRules.response("WO", "REJECTED", true)).isNull();
    }
}
