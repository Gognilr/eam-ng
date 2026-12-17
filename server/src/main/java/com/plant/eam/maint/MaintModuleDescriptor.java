package com.plant.eam.maint;

import com.plant.eam.common.module.*;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Component;

/** 09 §7、P3 §1.1：仅声明故障字典，不注册未交付的工单办理功能。 */
@Component
class MaintModuleDescriptor implements EamModule {
    // hardcode-ok: 02 §3 模块显示名是总规格指定的固定名称，不是岗位、人员或授权规则。
    static final String DISPLAY_NAME = "维修工单";

    public String code() {
        return "maint";
    }

    public String name() {
        return DISPLAY_NAME;
    }

    public Set<String> dependsOn() {
        return Set.of("config");
    }

    public boolean toggleable() {
        return false;
    }

    public List<ModulePermissionDef> permissions() {
        return List.of();
    }

    public List<ModuleMenuDef> menus() {
        return List.of();
    }

    public List<ModuleRuleSetTypeDef> ruleSetTypes() {
        return List.of();
    }

    public List<ModuleDictionaryTypeDef> dictionaryTypes() {
        return List.of(
                new ModuleDictionaryTypeDef(
                        "FAULT_CAUSE",
                        "故障原因",
                        true,
                        true,
                        null,
                        List.of(
                                new ModuleDictionaryItemDef(
                                        "DESIGN", "设计", null, 0, null, null, null),
                                new ModuleDictionaryItemDef(
                                        "MANUFACTURE", "制造", null, 1, null, null, null),
                                new ModuleDictionaryItemDef(
                                        "INSTALL", "安装", null, 2, null, null, null),
                                new ModuleDictionaryItemDef(
                                        "OPERATION", "操作", null, 3, null, null, null),
                                new ModuleDictionaryItemDef(
                                        "MAINTENANCE", "维护", null, 4, null, null, null),
                                new ModuleDictionaryItemDef(
                                        "WEAR", "磨损老化", null, 5, null, null, null),
                                new ModuleDictionaryItemDef(
                                        "EXTERNAL", "外部因素", null, 6, null, null, null))),
                new ModuleDictionaryTypeDef("FAULT_MEASURE", "处理措施", false, true, null, List.of()));
    }

    public List<ModuleNotifyEventDef> notifyEvents() {
        return List.of();
    }

    public List<ModuleDocTypeDef> docTypes() {
        return List.of();
    }

    public List<ModuleJobDef> jobs() {
        return List.of();
    }

    public List<ModuleExtensionDef> extensions() {
        return List.of();
    }

    public List<ModuleSyncDatasetDef> syncDatasets() {
        return List.of();
    }

    public String degradationNote() {
        return "本模块不可关闭，当前仅提供故障原因与处理措施字典。";
    }
}
