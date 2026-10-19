package com.plant.eam.audit.api;

import com.plant.eam.audit.AuditOfflineBootstrapWiring;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Profile;

@Configuration(proxyBeanMethods = false)
@Profile("offline-bootstrap")
@org.springframework.boot.autoconfigure.condition.ConditionalOnNotWebApplication
@Import(AuditOfflineBootstrapWiring.class)
public class AuditOfflineBootstrapConfiguration {}
