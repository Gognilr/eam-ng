package com.plant.eam.rule.app;

import com.plant.eam.common.api.BizException;
import com.plant.eam.common.module.EamModule;
import com.plant.eam.common.module.ModuleRuleFactDef;
import com.plant.eam.common.module.ModuleRuleSetTypeDef;
import com.plant.eam.rule.api.RuleFactCatalogApi;
import com.plant.eam.rule.domain.RuleErrors;
import com.plant.eam.rule.spi.RuleSetTypeContributor;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.springframework.stereotype.Component;

/** 汇总模块和受环境控制的规则集类型目录。 */
@Component
public final class RuleSetTypeCatalog implements RuleFactCatalogApi {

    private final Map<String, ModuleRuleSetTypeDef> types;

    public RuleSetTypeCatalog(List<EamModule> modules, List<RuleSetTypeContributor> contributors) {
        Map<String, ModuleRuleSetTypeDef> registered = new TreeMap<>();
        for (EamModule module : modules) addAll(registered, module.ruleSetTypes());
        for (RuleSetTypeContributor contributor : contributors) {
            addAll(registered, contributor.ruleSetTypes());
        }
        types = Map.copyOf(registered);
    }

    public List<ModuleRuleSetTypeDef> all() {
        return types.values().stream()
                .sorted(java.util.Comparator.comparing(ModuleRuleSetTypeDef::code))
                .toList();
    }

    public ModuleRuleSetTypeDef require(String code) {
        ModuleRuleSetTypeDef type = types.get(code);
        if (type == null) throw new BizException(RuleErrors.RULE_SET_NOT_FOUND);
        return type;
    }

    @Override
    public List<ModuleRuleFactDef> factsForDocType(String docType) {
        Map<String, ModuleRuleFactDef> facts = new TreeMap<>();
        for (ModuleRuleSetTypeDef type : types.values()) {
            if (!type.docType().equals(docType)) continue;
            for (ModuleRuleFactDef fact : type.facts()) {
                ModuleRuleFactDef previous = facts.putIfAbsent(fact.key(), fact);
                if (previous != null && !previous.equals(fact)) {
                    throw new IllegalStateException("同一单据类型的事实定义冲突：" + docType + "/" + fact.key());
                }
            }
        }
        return List.copyOf(facts.values());
    }

    private void addAll(
            Map<String, ModuleRuleSetTypeDef> target, List<ModuleRuleSetTypeDef> values) {
        for (ModuleRuleSetTypeDef type : values) {
            if (target.putIfAbsent(type.code(), type) != null) {
                throw new IllegalStateException("规则集类型编码重复：" + type.code());
            }
        }
    }
}
