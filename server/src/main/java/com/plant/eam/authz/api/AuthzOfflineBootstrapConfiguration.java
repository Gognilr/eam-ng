package com.plant.eam.authz.api;

import com.plant.eam.authz.AuthzOfflineBootstrapWiring;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Profile;

@Configuration(proxyBeanMethods = false)
@Profile("offline-bootstrap")
@org.springframework.boot.autoconfigure.condition.ConditionalOnNotWebApplication
@Import(AuthzOfflineBootstrapWiring.class)
public class AuthzOfflineBootstrapConfiguration {}
