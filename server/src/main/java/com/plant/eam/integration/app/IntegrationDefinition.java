package com.plant.eam.integration.app;

import java.util.Set;

record IntegrationDefinition(String code, String name, String ownerModule, Set<String> modes) {}
