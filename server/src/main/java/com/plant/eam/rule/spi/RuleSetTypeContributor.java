package com.plant.eam.rule.spi;

import com.plant.eam.common.module.ModuleRuleSetTypeDef;
import java.util.List;

/** 按环境或扩展点注册规则集类型。 */
public interface RuleSetTypeContributor {
    List<ModuleRuleSetTypeDef> ruleSetTypes();
}
