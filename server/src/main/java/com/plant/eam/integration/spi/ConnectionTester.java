package com.plant.eam.integration.spi;

import com.plant.eam.integration.api.IntegrationConnectionResult;
import com.plant.eam.integration.api.IntegrationExecutionContext;

/** Performs the owning integration's connection check. */
public interface ConnectionTester {

    String integrationCode();

    IntegrationConnectionResult test(IntegrationExecutionContext context) throws Exception;
}
