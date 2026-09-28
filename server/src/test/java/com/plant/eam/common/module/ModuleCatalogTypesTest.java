package com.plant.eam.common.module;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class ModuleCatalogTypesTest {

    @Test
    @DisplayName("规则集清单集合在构造时复制为不可变集合")
    void ruleSetMetadataIsImmutable() {
        List<ModuleRuleFactDef> facts = new ArrayList<>();
        Set<RuleHitPolicy> policies = new HashSet<>();
        policies.add(RuleHitPolicy.FIRST);
        ModuleRuleSetTypeDef definition =
                new ModuleRuleSetTypeDef(
                        "TEST",
                        "测试",
                        "TEST_DOC",
                        facts,
                        List.of(),
                        policies,
                        RuleHitPolicy.FIRST,
                        "P2");

        facts.add(
                new ModuleRuleFactDef(
                        "test.value", "值", RuleFactType.STRING, null, null, null, null));
        policies.add(RuleHitPolicy.MERGE);

        assertThat(definition.facts()).isEmpty();
        assertThat(definition.allowedHitPolicies()).containsExactly(RuleHitPolicy.FIRST);
        assertThatThrownBy(() -> definition.allowedHitPolicies().add(RuleHitPolicy.COLLECT))
                .isInstanceOf(UnsupportedOperationException.class);
    }
}
