package com.plant.eam.feature.scenario;

import static org.assertj.core.api.Assertions.assertThat;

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
import com.plant.eam.feature.api.DefaultExtension;
import com.plant.eam.feature.api.ExtensionImpl;
import com.plant.eam.feature.api.Extensions;
import com.plant.eam.feature.api.ModuleStateView;
import com.plant.eam.feature.api.ModuleToggleCommand;
import com.plant.eam.feature.app.FeatureManagementService;
import com.plant.eam.support.DemoIntegrationTest;
import com.plant.eam.support.DemoScenarioSupport;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;

@DemoIntegrationTest
@Import(AC_FEATURE_002_ExtensionSwitchTest.ExtensionFixtureConfiguration.class)
class AC_FEATURE_002_ExtensionSwitchTest extends DemoScenarioSupport {

    private static final String PROVIDER_MODULE = "feature-test-extension-provider";

    @Autowired private FeatureManagementService service;

    @Test
    @DisplayName("AC-FEATURE-002 提供方启停切换扩展实现，无提供方时使用默认实现")
    void resolvesProviderAndFallbackFromModuleState() {
        DemoUsers users = createDemoUsers();
        ModuleStateView state = state();
        if (!state.enabled()) {
            state =
                    service.toggle(
                            PROVIDER_MODULE,
                            true,
                            new ModuleToggleCommand("验收准备", state.version()),
                            users.authorUserId());
        }

        assertThat(Extensions.get(SwitchableExtension.class).name()).isEqualTo("provider");
        assertThat(Extensions.get(UnprovidedExtension.class).name()).isEqualTo("default");

        ModuleStateView disabled =
                service.toggle(
                        PROVIDER_MODULE,
                        false,
                        new ModuleToggleCommand("验收停用", state.version()),
                        users.authorUserId());
        assertThat(Extensions.get(SwitchableExtension.class).name()).isEqualTo("default");

        service.toggle(
                PROVIDER_MODULE,
                true,
                new ModuleToggleCommand("验收恢复", disabled.version()),
                users.authorUserId());
        assertThat(Extensions.get(SwitchableExtension.class).name()).isEqualTo("provider");
    }

    private ModuleStateView state() {
        return service.list().stream()
                .filter(module -> module.code().equals(PROVIDER_MODULE))
                .findFirst()
                .orElseThrow();
    }

    public interface SwitchableExtension {
        String name();
    }

    public interface UnprovidedExtension {
        String name();
    }

    @DefaultExtension
    public static class SwitchableFallback implements SwitchableExtension {
        @Override
        public String name() {
            return "default";
        }
    }

    @ExtensionImpl(module = PROVIDER_MODULE)
    public static class SwitchableProvider implements SwitchableExtension {
        @Override
        public String name() {
            return "provider";
        }
    }

    @DefaultExtension
    public static class UnprovidedFallback implements UnprovidedExtension {
        @Override
        public String name() {
            return "default";
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class ExtensionFixtureConfiguration {

        @Bean
        EamModule extensionProviderModule() {
            return new ExtensionTestModule();
        }

        @Bean
        SwitchableFallback switchableFallback() {
            return new SwitchableFallback();
        }

        @Bean
        SwitchableProvider switchableProvider() {
            return new SwitchableProvider();
        }

        @Bean
        UnprovidedFallback unprovidedFallback() {
            return new UnprovidedFallback();
        }
    }

    private static final class ExtensionTestModule implements EamModule {

        @Override
        public String code() {
            return PROVIDER_MODULE;
        }

        @Override
        public String name() {
            return "扩展点验收提供方";
        }

        @Override
        public Set<String> dependsOn() {
            return Set.of();
        }

        @Override
        public boolean toggleable() {
            return true;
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
            return List.of(
                    new ModuleExtensionDef(SwitchableExtension.class, SwitchableProvider.class));
        }

        @Override
        public List<ModuleSyncDatasetDef> syncDatasets() {
            return List.of();
        }

        @Override
        public String degradationNote() {
            return "验收时使用扩展点默认实现";
        }
    }
}
