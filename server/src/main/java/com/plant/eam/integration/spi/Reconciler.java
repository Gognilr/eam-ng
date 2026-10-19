package com.plant.eam.integration.spi;

import com.plant.eam.integration.api.IntegrationExecutionContext;
import com.plant.eam.integration.api.IntegrationReconciliationResult;

/** Performs an integration-specific reconciliation without exposing its storage to integration. */
public interface Reconciler {

    String integrationCode();

    IntegrationReconciliationResult reconcile(IntegrationExecutionContext context) throws Exception;
}
