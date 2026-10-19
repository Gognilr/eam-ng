package com.plant.eam.rule.app;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.plant.eam.common.api.BizException;
import com.plant.eam.common.module.ModuleRuleOutputDef;
import com.plant.eam.common.module.RuleOutputType;
import com.plant.eam.rule.domain.RuleErrors;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class RuleOutputValidatorTest {

    @Test
    void rejectsApproverSpecUntilItsOutputShapeIsSpecified() {
        RuleOutputValidator validator = new RuleOutputValidator();
        ModuleRuleOutputDef definition =
                new ModuleRuleOutputDef(
                        "approver", "审批人", RuleOutputType.APPROVER_SPEC, true, null, false, null);
        Map<String, Object> value =
                Map.of("approver", Map.of("type", "USERS", "userIds", List.of("user-id")));

        BizException exception =
                assertThrows(
                        BizException.class, () -> validator.validate(value, List.of(definition)));

        assertEquals(RuleErrors.OUTPUT_INVALID.code(), exception.code());
        assertEquals("规则输出无效：APPROVER_SPEC 输出结构尚未明确（Q-110）", exception.getMessage());
    }
}
