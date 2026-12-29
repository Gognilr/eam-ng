package com.plant.eam.common.config;

import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;

/** 在扫描业务组件和执行迁移前拒绝混合环境。 */
public final class ProductionProfileGuard
        implements ApplicationContextInitializer<ConfigurableApplicationContext> {
    @Override
    public void initialize(ConfigurableApplicationContext context) {
        var environment = context.getEnvironment();
        if (environment.matchesProfiles("prod") && environment.matchesProfiles("dev", "test")) {
            throw new IllegalStateException("生产环境不能同时启用开发或测试配置。");
        }
    }
}
