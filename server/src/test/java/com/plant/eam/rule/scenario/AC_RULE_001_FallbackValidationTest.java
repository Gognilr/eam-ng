package com.plant.eam.rule.scenario;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.plant.eam.rule.domain.RuleRowDefinition;
import com.plant.eam.rule.domain.RuleSetValidator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class AC_RULE_001_FallbackValidationTest {

    private final RuleSetValidator validator = new RuleSetValidator();

    @Test
    @DisplayName("AC-RULE-001 草稿缺少兜底行时拒绝发布")
    void draftWithoutFallbackIsRejected() {
        RuleRowDefinition row =
                new RuleRowDefinition(
                        UUID.randomUUID(),
                        1,
                        Map.of("fact", "wo.cost", "op", "gte", "value", 10000),
                        Map.of("flowCode", "DEMO_SINGLE_APPROVAL"));

        assertThatThrownBy(() -> validator.requireFallback(List.of(row), List.of("flowCode")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("兜底");
    }
}
