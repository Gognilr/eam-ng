package com.plant.eam.authz;

import com.plant.eam.authz.api.*;
import com.plant.eam.authz.app.InitialAdministratorPermissionSeed;
import com.plant.eam.authz.app.InitialAdministratorRoleAdapter;
import com.plant.eam.common.Ids;
import com.plant.eam.common.module.EamModule;
import com.plant.eam.iam.spi.InitialAdministratorRoleGrant;
import java.time.Clock;
import java.util.List;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.ObjectMapper;

@Configuration(proxyBeanMethods = false)
@Profile("offline-bootstrap")
@org.springframework.boot.autoconfigure.condition.ConditionalOnNotWebApplication
public class AuthzOfflineBootstrapWiring {
    @Bean
    EamModule offlineAuthzModule() {
        return new AuthzModuleDescriptor();
    }

    @Bean
    InitialAdministratorRoleGrant offlineAdministratorRole(
            JdbcTemplate jdbc, Clock clock, Ids ids, List<EamModule> modules, ObjectMapper mapper) {
        return new InitialAdministratorRoleAdapter(
                jdbc,
                clock,
                ids,
                new InitialAdministratorPermissionSeed(jdbc, mapper, modules, clock));
    }
}
