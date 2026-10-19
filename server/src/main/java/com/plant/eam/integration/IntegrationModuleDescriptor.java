package com.plant.eam.integration;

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

@Component
class IntegrationModuleDescriptor implements EamModule {

    @Override
    public String code() {
        return "integration";
    }

    @Override
    public String name() {
        return "集成框架";
    }

    @Override
    public Set<String> dependsOn() {
        return Set.of("config", "audit", "feature");
    }

    @Override
    public boolean toggleable() {
        return false;
    }

    @Override
    public List<ModulePermissionDef> permissions() {
        return List.of(
                new ModulePermissionDef("ops:integration:view", "ops", "查看集成状态", "ACTION", null, 0),
                new ModulePermissionDef(
                        "ops:integration:edit", "ops", "维护集成配置", "ACTION", null, 1));
    }

    @Override
    public List<ModuleMenuDef> menus() {
        return List.of();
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
                new ModuleJobDef("integration.deliver", "每 5 秒", "投递发件箱", true),
                new ModuleJobDef("integration.probe", "每 5 分钟", "试探熔断中的集成", true),
                new ModuleJobDef(
                        "integration.reconcile", "每天 03:00 Asia/Shanghai", "执行集成对账", true));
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
        return "集成框架不可关闭";
    }
}
