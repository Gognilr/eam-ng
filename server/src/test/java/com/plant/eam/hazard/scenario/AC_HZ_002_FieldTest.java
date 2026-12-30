package com.plant.eam.hazard.scenario;

import static org.assertj.core.api.Assertions.*;

import com.plant.eam.common.api.BizException;
import com.plant.eam.hazard.domain.HazardRules;
import java.util.*;
import org.junit.jupiter.api.*;

@DisplayName("AC-HZ-002 核实退回须有真实原因")
class AC_HZ_002_FieldTest {
    @Test
    void field() {
        assertThatThrownBy(() -> HazardRules.reason(" ")).isInstanceOf(BizException.class);
        assertThat(HazardRules.reason("  复核后排除  ")).isEqualTo("复核后排除");
    }
}
