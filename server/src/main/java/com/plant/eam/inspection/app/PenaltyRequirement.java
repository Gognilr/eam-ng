package com.plant.eam.inspection.app;

import com.plant.eam.config.api.FlagRequirement;
import com.plant.eam.rule.api.RuleEngine;
import org.springframework.stereotype.Component;

@Component
class PenaltyRequirement implements FlagRequirement {
    private final RuleEngine rules;

    PenaltyRequirement(RuleEngine rules) {
        this.rules = rules;
    }

    public String code() {
        return "inspection.missed-penalty";
    }

    public String blocked(long version, boolean enabling) {
        return rules.published("INSP_PENALTY") ? null : "须先发布并生效漏检扣分规则";
    }
}
