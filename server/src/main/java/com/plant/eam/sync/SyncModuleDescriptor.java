package com.plant.eam.sync;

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
class SyncModuleDescriptor implements EamModule {

    @Override
    public String code() {
        return "sync";
    }

    @Override
    public String name() {
        return "移動同步";
    }

    @Override
    public Set<String> dependsOn() {
        return Set.of("iam", "file", "feature", "audit", "config");
    }

    @Override
    public boolean toggleable() {
        return false;
    }

    @Override
    public List<ModulePermissionDef> permissions() {
        return List.of(
                new ModulePermissionDef(
                        "sync:review:propose", "sync", "提出同步核实意见", "ACTION", null, 0),
                new ModulePermissionDef(
                        "sync:review:confirm", "sync", "复核同步结果", "ACTION", null, 1));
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
                new ModuleJobDef(
                        "sync.tombstone-cleanup", "每天 04:30", "清理保留期超过 90 天的移动同步删除标记", true));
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
        return "仅编排模块提供的同步能力；缺失或范围未验证的提供方拒绝请求";
    }
}
