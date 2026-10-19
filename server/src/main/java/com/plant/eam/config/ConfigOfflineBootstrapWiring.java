package com.plant.eam.config;

import com.plant.eam.common.module.EamModule;
import com.plant.eam.config.api.*;
import com.plant.eam.config.app.ParamQueryService;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;

@Configuration(proxyBeanMethods = false)
@Profile("offline-bootstrap")
@org.springframework.boot.autoconfigure.condition.ConditionalOnNotWebApplication
public class ConfigOfflineBootstrapWiring {
    @Bean
    ParamApi offlineParameters(JdbcTemplate jdbc) {
        return new ParamQueryService(jdbc);
    }

    @Bean
    EamModule offlineConfigModule() {
        return new ConfigModuleDescriptor();
    }
}
