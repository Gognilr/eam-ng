package com.plant.eam.file;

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
class FileModuleDescriptor implements EamModule {

    @Override
    public String code() {
        return "file";
    }

    @Override
    public String name() {
        return "文件";
    }

    @Override
    public Set<String> dependsOn() {
        return Set.of("authz", "audit", "config", "iam", "org", "lifecycle");
    }

    @Override
    public boolean toggleable() {
        return false;
    }

    @Override
    public List<ModulePermissionDef> permissions() {
        return List.of(
                new ModulePermissionDef("ops:storage:view", "ops", "查看存储状态", "ACTION", null, 0),
                new ModulePermissionDef("ops:storage:manage", "ops", "维护存储配置", "ACTION", null, 1));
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
                new ModuleJobDef("file.archive-process", "每 5 秒", "处理待归档文件", true),
                new ModuleJobDef("file.upload-expiry", "每 1 小时", "清理过期分片上传", true),
                new ModuleJobDef("file.temporary-object-expiry", "每 1 小时", "清理过期临时对象", true));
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
        return "文件模块不可关闭。";
    }
}
