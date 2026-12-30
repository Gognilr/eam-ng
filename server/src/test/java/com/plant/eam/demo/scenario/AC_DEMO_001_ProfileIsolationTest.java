package com.plant.eam.demo.scenario;

import static org.assertj.core.api.Assertions.assertThat;

import com.plant.eam.demo.web.DemoRequestController;
import com.plant.eam.rule.spi.RuleSetTypeContributor;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.FilterType;

class AC_DEMO_001_ProfileIsolationTest {

    @Test
    @DisplayName("AC-DEMO-001 生产不得混用演示环境，保留单独的开发及测试启动")
    void mixedProfilesAreRejectedBeforeRefresh() {
        var guard = new com.plant.eam.common.config.ProductionProfileGuard();
        for (String profile : java.util.List.of("dev", "test")) {
            try (var context =
                    new org.springframework.context.support.GenericApplicationContext()) {
                context.getEnvironment().setActiveProfiles(profile);
                guard.initialize(context);
                context.getEnvironment().setActiveProfiles(profile, "prod");
                org.assertj.core.api.Assertions.assertThatThrownBy(() -> guard.initialize(context))
                        .isInstanceOf(IllegalStateException.class);
            }
        }
    }

    @Test
    @DisplayName("AC-DEMO-001 示例接口仅在 dev、test 环境注册")
    void demoRoutesAreNotRegisteredInProduction() {
        new ApplicationContextRunner()
                .withInitializer(context -> context.getEnvironment().setActiveProfiles("prod"))
                .withUserConfiguration(DemoControllerScan.class)
                .run(context -> assertThat(context).doesNotHaveBean(DemoRequestController.class));
    }

    @Test
    @DisplayName("AC-DEMO-001 示例规则类型仅在 dev、test 环境登记")
    void demoRuleTypeIsNotRegisteredInProduction() {
        new ApplicationContextRunner()
                .withInitializer(context -> context.getEnvironment().setActiveProfiles("prod"))
                .withUserConfiguration(DemoRuleTypeScan.class)
                .run(context -> assertThat(context).doesNotHaveBean(RuleSetTypeContributor.class));

        new ApplicationContextRunner()
                .withInitializer(context -> context.getEnvironment().setActiveProfiles("test"))
                .withUserConfiguration(DemoRuleTypeScan.class)
                .run(context -> assertThat(context).hasSingleBean(RuleSetTypeContributor.class));
    }

    @Configuration(proxyBeanMethods = false)
    @ComponentScan(
            basePackageClasses = DemoRequestController.class,
            useDefaultFilters = false,
            includeFilters =
                    @ComponentScan.Filter(
                            type = FilterType.ASSIGNABLE_TYPE,
                            classes = DemoRequestController.class))
    static class DemoControllerScan {}

    @Configuration(proxyBeanMethods = false)
    @ComponentScan(
            basePackages = "com.plant.eam.rule.app",
            useDefaultFilters = false,
            includeFilters =
                    @ComponentScan.Filter(
                            type = FilterType.ASSIGNABLE_TYPE,
                            classes = RuleSetTypeContributor.class))
    static class DemoRuleTypeScan {}
}
