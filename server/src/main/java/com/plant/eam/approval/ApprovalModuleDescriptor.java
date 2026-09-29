package com.plant.eam.approval;

import com.plant.eam.common.module.EamModule;
import com.plant.eam.common.module.ModulePermissionDef;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Component;

/** Declares approval module permissions and dependency boundaries. */
@Component
class ApprovalModuleDescriptor implements EamModule {

    @Override
    public String code() {
        return "approval";
    }

    @Override
    public String name() {
        return "审批";
    }

    @Override
    public Set<String> dependsOn() {
        return Set.of("lifecycle", "rule", "authz", "org", "iam", "audit", "notify", "config");
    }

    @Override
    public boolean toggleable() {
        return false;
    }

    @Override
    public List<ModulePermissionDef> permissions() {
        return List.of(
                new ModulePermissionDef("sys:flow:view", "approval", "查看审批流", "ACTION", null, 0),
                new ModulePermissionDef("sys:flow:edit", "approval", "维护审批流", "ACTION", null, 1),
                new ModulePermissionDef("sys:flow:publish", "approval", "发布审批流", "ACTION", null, 2),
                new ModulePermissionDef(
                        "sys:flow:admin", "approval", "管理审批流待办", "ACTION", null, 3));
    }

    @Override
    public List<com.plant.eam.common.module.ModuleMenuDef> menus() {
        return List.of();
    }

    @Override
    public List<com.plant.eam.common.module.ModuleRuleSetTypeDef> ruleSetTypes() {
        return List.of();
    }

    @Override
    public List<com.plant.eam.common.module.ModuleDictionaryTypeDef> dictionaryTypes() {
        return List.of();
    }

    @Override
    public List<com.plant.eam.common.module.ModuleNotifyEventDef> notifyEvents() {
        return List.of();
    }

    @Override
    public List<com.plant.eam.common.module.ModuleDocTypeDef> docTypes() {
        return List.of();
    }

    @Override
    public List<com.plant.eam.common.module.ModuleJobDef> jobs() {
        return List.of(
                new com.plant.eam.common.module.ModuleJobDef(
                        "approval.task-timeout", "每 10 分钟", "处理超时审批任务", true),
                new com.plant.eam.common.module.ModuleJobDef(
                        "approval.delegation-expire", "每 1 小时", "结束过期审批委托", true));
    }

    @Override
    public List<com.plant.eam.common.module.ModuleExtensionDef> extensions() {
        return List.of();
    }

    @Override
    public List<com.plant.eam.common.module.ModuleSyncDatasetDef> syncDatasets() {
        return List.of();
    }

    @Override
    public String degradationNote() {
        return "审批模块不可关闭";
    }
}
