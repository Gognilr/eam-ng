package com.plant.eam.inspection.scenario;

import static org.assertj.core.api.Assertions.*;

import com.plant.eam.common.api.BizException;
import com.plant.eam.inspection.domain.FieldRules;
import java.util.*;
import org.junit.jupiter.api.*;

@DisplayName("AC-INSP-013 四十个参数同表，参考位号不能重复或漏填")
class AC_INSP_013_FieldTest {
    @Test
    void field() {
        var tags = java.util.stream.IntStream.range(0, 40).mapToObj(n -> "PT" + n).toList();
        assertThat(FieldRules.columns(tags, tags.reversed()))
                .containsExactlyElementsOf(tags.reversed());
        assertThatThrownBy(() -> FieldRules.columns(tags, tags.subList(1, 40)))
                .isInstanceOf(BizException.class);
        assertThatThrownBy(() -> FieldRules.columns(tags, Collections.nCopies(40, "PT1")))
                .isInstanceOf(BizException.class);
    }
}
