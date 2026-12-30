package com.plant.eam.hazard.scenario;

import static org.assertj.core.api.Assertions.*;

import com.plant.eam.hazard.domain.HazardRules;
import java.util.*;
import org.junit.jupiter.api.*;

@DisplayName("AC-HZ-001 缺失来源证据不得冒充待核实")
class AC_HZ_001_FieldTest {
    @Test
    void field() {
        assertThat(HazardRules.stage(false, true)).isEqualTo("DRAFT");
        assertThat(HazardRules.stage(true, false)).isEqualTo("DRAFT");
        assertThat(HazardRules.stage(true, true)).isEqualTo("PENDING_VERIFY");
    }
}
