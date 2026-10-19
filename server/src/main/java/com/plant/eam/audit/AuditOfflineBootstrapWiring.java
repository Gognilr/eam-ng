package com.plant.eam.audit;

import com.plant.eam.audit.api.*;
import com.plant.eam.audit.app.AuditHashService;
import com.plant.eam.common.Ids;
import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.ObjectMapper;

@Configuration(proxyBeanMethods = false)
@Profile("offline-bootstrap")
@org.springframework.boot.autoconfigure.condition.ConditionalOnNotWebApplication
public class AuditOfflineBootstrapWiring {
    @Bean
    AuditApi offlineAudit(JdbcTemplate jdbc, ObjectMapper mapper, Ids ids, Clock clock) {
        return new AuditHashService(jdbc, mapper, ids, clock);
    }
}
