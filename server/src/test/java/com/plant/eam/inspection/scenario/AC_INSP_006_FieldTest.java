package com.plant.eam.inspection.scenario;

import static org.assertj.core.api.Assertions.*;

import com.plant.eam.inspection.domain.AnomalyRules;
import java.util.*;
import org.junit.jupiter.api.*;

@DisplayName("AC-INSP-006 双线先后结束均不代决销除")
class AC_INSP_006_FieldTest {
    @Test
    void field() {
        for (var target : List.of("WO", "HAZARD"))
            for (var state : List.of("CLOSED", "VOIDED", "NOT_HAZARD"))
                assertThat(AnomalyRules.response(target, state, true)).isNull();
    }
}
