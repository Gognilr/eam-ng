package com.plant.eam.demo.scenario;

import static org.assertj.core.api.Assertions.assertThat;

import com.plant.eam.demo.web.DemoRequestController;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.FilterType;

class AC_DEMO_001_ProfileIsolationTest {

    @Test
    @DisplayName("AC-DEMO-001 示例接口仅在 dev、test 环境注册")
    void demoRoutesAreNotRegisteredInProduction() {
        new ApplicationContextRunner()
                .withInitializer(context -> context.getEnvironment().setActiveProfiles("prod"))
                .withUserConfiguration(DemoControllerScan.class)
                .run(context -> assertThat(context).doesNotHaveBean(DemoRequestController.class));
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
}
