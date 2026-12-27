package com.plant.eam.inspection.scenario;

import static com.plant.eam.inspection.api.InspectionModel.*;

import static org.assertj.core.api.Assertions.*;

import com.plant.eam.inspection.domain.CheckRules;

import org.junit.jupiter.api.*;

import java.math.BigDecimal;
import java.util.*;

@DisplayName("AC-INSP-003 运行、备用和检修取不同检查项")
class AC_INSP_003_ApplicabilityTest {
    @Test
    void maintenanceSkipsEvenWhenSelected() {
        assertThat(CheckRules.applies(true, List.of(UseState.RUNNING), "STANDBY")).isFalse();
        assertThat(CheckRules.applies(true, List.of(UseState.STANDBY), "STANDBY")).isTrue();
        assertThat(CheckRules.applies(true, List.of(UseState.RUNNING), "RUNNING")).isTrue();
        assertThat(CheckRules.applies(true, List.of(UseState.UNDER_REPAIR), "UNDER_REPAIR"))
                .isFalse();
        assertThat(CheckRules.applies(false, List.of(UseState.RUNNING), "RUNNING")).isFalse();
    }

    @Test
    void alarmEnclosesWarningAndBoundaryIsNotExceedance() {
        var low = BigDecimal.ONE;
        var high = BigDecimal.TEN;
        assertThat(CheckRules.measure(high, low, high, null, null)).isEqualTo(ResultLevel.NORMAL);
        assertThat(CheckRules.measure(BigDecimal.ZERO, low, high, null, null))
                .isEqualTo(ResultLevel.WARN);
        assertThat(CheckRules.measure(BigDecimal.ZERO, low, high, low, null))
                .isEqualTo(ResultLevel.ALARM);
        assertThatThrownBy(() -> CheckRules.limits(low, high, high, null))
                .isInstanceOf(com.plant.eam.common.api.BizException.class);
    }
}
