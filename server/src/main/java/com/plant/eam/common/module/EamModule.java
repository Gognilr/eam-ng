package com.plant.eam.common.module;

import java.util.List;
import java.util.Set;

/** A module's catalog of capabilities and metadata. */
public interface EamModule {

    String code();

    String name();

    Set<String> dependsOn();

    boolean toggleable();

    List<ModulePermissionDef> permissions();

    List<ModuleMenuDef> menus();

    List<ModuleRuleSetTypeDef> ruleSetTypes();

    List<ModuleDictionaryTypeDef> dictionaryTypes();

    List<ModuleNotifyEventDef> notifyEvents();

    List<ModuleDocTypeDef> docTypes();

    List<ModuleJobDef> jobs();

    default List<ModuleFeatureDef> subFeatures() {
        return List.of();
    }

    List<ModuleExtensionDef> extensions();

    List<ModuleSyncDatasetDef> syncDatasets();

    String degradationNote();
}
