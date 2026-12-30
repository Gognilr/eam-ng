package com.plant.eam.inspection.scenario;

import static org.assertj.core.api.Assertions.*;

import com.plant.eam.common.api.BizException;
import com.plant.eam.inspection.domain.FieldRules;
import java.util.*;
import org.junit.jupiter.api.*;

@DisplayName("AC-INSP-012 专项按责任单位唯一分解且问题保留说明")
class AC_INSP_012_FieldTest {
    @Test
    void field() {
        var units = List.of(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());
        assertThat(FieldRules.units(units)).containsExactlyElementsOf(units);
        assertThatThrownBy(() -> FieldRules.units(List.of(units.getFirst(), units.getFirst())))
                .isInstanceOf(BizException.class);
        assertThatThrownBy(() -> FieldRules.result("ISSUE", "  ")).isInstanceOf(BizException.class);
    }
}
