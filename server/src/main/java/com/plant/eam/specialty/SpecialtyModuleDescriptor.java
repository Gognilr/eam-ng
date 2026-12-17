package com.plant.eam.specialty;

import com.plant.eam.common.module.*;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Component;

/** 09 §7、P3 §1.1：仅声明特种设备目录类型，不预置目录项或未实现的检验能力。 */
@Component
class SpecialtyModuleDescriptor implements EamModule {
    public String code() {
        return "specialty";
    }

    public String name() {
        return "专业管理";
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
                new ModuleDictionaryTypeDef("SE_CATALOG", "特种设备种类", true, true, null, List.of()));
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
        return "专业管理模块不可关闭，当前仅登记特种设备目录类型。";
    }
}
