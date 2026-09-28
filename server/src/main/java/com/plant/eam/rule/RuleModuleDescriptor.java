package com.plant.eam.rule;

import com.plant.eam.common.module.EamModule;
import com.plant.eam.common.module.ModuleDictionaryTypeDef;
import com.plant.eam.common.module.ModuleDocTypeDef;
import com.plant.eam.common.module.ModuleExtensionDef;
import com.plant.eam.common.module.ModuleJobDef;
import com.plant.eam.common.module.ModuleMenuDef;
import com.plant.eam.common.module.ModuleNotifyEventDef;
import com.plant.eam.common.module.ModulePermissionDef;
import com.plant.eam.common.module.ModuleRuleSetTypeDef;
import com.plant.eam.common.module.ModuleSyncDatasetDef;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Component;

/** 规则模块权限目录。 */
@Component
class RuleModuleDescriptor implements EamModule {

    @Override
    public String code() {
        return "rule";
    }

    @Override
    public String name() {
        return "条件与规则集";
    }

    @Override
    public Set<String> dependsOn() {
        return Set.of("org", "config", "authz", "audit", "iam");
    }

    @Override
    public boolean toggleable() {
        return false;
    }

    @Override
    public List<ModulePermissionDef> permissions() {
        return List.of(
                new ModulePermissionDef("sys:rule:view", code(), "查看规则集", "ACTION", null, 0),
                new ModulePermissionDef("sys:rule:edit", code(), "维护规则集", "ACTION", null, 0),
                new ModulePermissionDef("sys:rule:publish", code(), "发布规则集", "ACTION", null, 0));
    }

    @Override
    public List<ModuleMenuDef> menus() {
        return List.of(
                new ModuleMenuDef(
                        "rule:sets:list",
                        code(),
                        null,
                        "规则集管理",
                        "/rule/sets",
                        null,
                        "sys:rule:view",
                        200));
    }

    @Override
    public List<ModuleRuleSetTypeDef> ruleSetTypes() {
        return List.of();
    }

    @Override
    public List<ModuleDictionaryTypeDef> dictionaryTypes() {
        return List.of();
    }

    @Override
    public List<ModuleNotifyEventDef> notifyEvents() {
        return List.of();
    }

    @Override
    public List<ModuleDocTypeDef> docTypes() {
        return List.of();
    }

    @Override
    public List<ModuleJobDef> jobs() {
        return List.of(
                new ModuleJobDef("rule.simulation-process", "每 5 秒", "领取并执行待处理的批量规则试算任务", true));
    }

    @Override
    public List<ModuleExtensionDef> extensions() {
        return List.of();
    }

    @Override
    public List<ModuleSyncDatasetDef> syncDatasets() {
        return List.of();
    }

    @Override
    public String degradationNote() {
        return "规则类型目录是规则求值、维护和试算的基础，不能关闭";
    }
}
