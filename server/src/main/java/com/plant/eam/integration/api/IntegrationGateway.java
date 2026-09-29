package com.plant.eam.integration.api;

import java.util.UUID;

/** Enqueues integration work in the caller's transaction. */
public interface IntegrationGateway {

    UUID enqueue(IntegrationEnqueueCommand command);
}
