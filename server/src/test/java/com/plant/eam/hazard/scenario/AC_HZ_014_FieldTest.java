package com.plant.eam.hazard.scenario;

import static org.assertj.core.api.Assertions.*;

import com.plant.eam.hazard.domain.HazardRules;
import java.util.*;
import org.junit.jupiter.api.*;

@DisplayName("AC-HZ-014 双支回执只推进原分支后续版本")
class AC_HZ_014_FieldTest {
    @Test
    void field() {
        assertThat(HazardRules.newer(2, 3)).isTrue();
        assertThat(HazardRules.newer(2, 2)).isFalse();
        assertThat(HazardRules.newer(2, 1)).isFalse();
    }
}
