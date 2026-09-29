package com.plant.eam.notify;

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
class NotifyModuleDescriptor implements EamModule {

    @Override
    public String code() {
        return "notify";
    }

    @Override
    public String name() {
        return "通知";
    }

    @Override
    public Set<String> dependsOn() {
        return Set.of(
                "org",
                "iam",
                "authz",
                "config",
                "integration",
                "feature",
                "rule",
                "lifecycle",
                "schedule",
                "audit");
    }

    @Override
    public boolean toggleable() {
        return false;
    }

    @Override
    public List<ModulePermissionDef> permissions() {
        return List.of(
                new ModulePermissionDef("sys:notify:edit", "notify", "维护通知规则", "ACTION", null, 0),
                new ModulePermissionDef("sys:notify:view", "notify", "查看通知统计", "ACTION", null, 1));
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
                new ModuleJobDef("notify.dispatch", "每 10 秒", "投递到期的通知渠道记录", true),
                new ModuleJobDef("notify.digest", "每 10 秒复核计划时间", "按参数计算的时间投递每日汇总", true),
                new ModuleJobDef("notify.escalation", "一次性", "升级未确认或未处理的通知", false),
                new ModuleJobDef("notify.repeat", "一次性", "重复投递未处理的通知", false));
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
        return "通知模块不可关闭";
    }
}
