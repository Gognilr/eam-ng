package com.plant.eam.config.api;

import com.plant.eam.config.ConfigOfflineBootstrapWiring;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Profile;

@Configuration(proxyBeanMethods = false)
@Profile("offline-bootstrap")
@org.springframework.boot.autoconfigure.condition.ConditionalOnNotWebApplication
@Import(ConfigOfflineBootstrapWiring.class)
public class ConfigOfflineBootstrapConfiguration {}
