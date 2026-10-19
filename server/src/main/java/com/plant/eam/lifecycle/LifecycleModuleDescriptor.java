package com.plant.eam.lifecycle;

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
class LifecycleModuleDescriptor implements EamModule {

    @Override
    public String code() {
        return "lifecycle";
    }

    @Override
    public String name() {
        return "单据生命周期";
    }

    @Override
    public Set<String> dependsOn() {
        return Set.of("rule", "authz", "audit", "config", "iam");
    }

    @Override
    public boolean toggleable() {
        return false;
    }

    @Override
    public List<ModulePermissionDef> permissions() {
        return List.of(
                new ModulePermissionDef("sys:link:remove", code(), "解除单据关联", "ACTION", null, 0));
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
        return List.of();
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
        return "单据状态、关联和操作历史是平台基础能力，不能关闭。";
    }
}
