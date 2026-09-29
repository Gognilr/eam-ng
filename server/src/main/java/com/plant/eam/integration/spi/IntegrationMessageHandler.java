package com.plant.eam.integration.spi;

import com.plant.eam.integration.api.IntegrationDeliveryResult;
import com.plant.eam.integration.api.IntegrationExecutionContext;
import com.plant.eam.integration.api.IntegrationMessage;

/** Implemented by the module that owns a concrete outbound adapter. */
public interface IntegrationMessageHandler {

    String integrationCode();

    String messageType();

    IntegrationDeliveryResult deliver(
            IntegrationExecutionContext context, IntegrationMessage message) throws Exception;
}
