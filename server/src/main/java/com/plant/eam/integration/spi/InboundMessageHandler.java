package com.plant.eam.integration.spi;

import com.plant.eam.integration.api.IntegrationExecutionContext;
import tools.jackson.databind.JsonNode;

/** Handles a verified inbound callback owned by a concrete integration module. */
public interface InboundMessageHandler {

    String integrationCode();

    String operation();

    void handle(IntegrationExecutionContext context, JsonNode body) throws Exception;
}
