package com.plant.eam.feature.app;

import com.plant.eam.common.api.ModuleStatusApi;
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
import org.springframework.beans.factory.support.StaticListableBeanFactory;

public final class ExtensionRegistryTestSupport {

    private ExtensionRegistryTestSupport() {}

    public static void duplicateProviderStartup() {
        EamModule first = new ProviderModule("provider-a");
        EamModule second = new ProviderModule("provider-b");
        ModuleStatusApi moduleStatusApi = ignored -> true;
        ExtensionRegistry registry =
                new ExtensionRegistry(
                        new StaticListableBeanFactory(), moduleStatusApi, List.of(first, second));
        registry.afterSingletonsInstantiated();
    }

    private static final class ProviderModule implements EamModule {

        private final String code;

        private ProviderModule(String code) {
            this.code = code;
        }

        @Override
        public String code() {
            return code;
        }

        @Override
        public String name() {
            return code;
        }

        @Override
        public Set<String> dependsOn() {
            return Set.of();
        }

        @Override
        public boolean toggleable() {
            return false;
        }

        @Override
        public List<ModulePermissionDef> permissions() {
            return List.of();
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
            return List.of(new ModuleExtensionDef(SharedExtension.class, Object.class));
        }

        @Override
        public List<ModuleSyncDatasetDef> syncDatasets() {
            return List.of();
        }

        @Override
        public String degradationNote() {
            return "测试模块";
        }
    }

    private interface SharedExtension {}
}
