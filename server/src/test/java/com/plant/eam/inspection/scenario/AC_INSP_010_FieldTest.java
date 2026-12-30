package com.plant.eam.inspection.scenario;

import static org.assertj.core.api.Assertions.*;

import com.plant.eam.inspection.domain.FieldRules;
import java.util.*;
import org.junit.jupiter.api.*;

@DisplayName("AC-INSP-010 主备必须是两件原实物且状态一致")
class AC_INSP_010_FieldTest {
    @Test
    void field() {
        var a = UUID.randomUUID();
        var b = UUID.randomUUID();
        assertThat(FieldRules.switchable(a, b, "RUNNING", "STANDBY", true, false)).isTrue();
        assertThat(FieldRules.switchable(a, a, "RUNNING", "STANDBY", true, false)).isFalse();
        assertThat(FieldRules.switchable(a, b, "RUNNING", "UNDER_REPAIR", true, false)).isFalse();
        assertThat(FieldRules.switchable(a, b, "RUNNING", "STANDBY", false, false)).isFalse();
    }
}
