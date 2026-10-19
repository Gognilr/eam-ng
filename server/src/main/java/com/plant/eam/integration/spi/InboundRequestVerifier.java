package com.plant.eam.integration.spi;

import com.plant.eam.integration.api.IntegrationExecutionContext;
import java.util.List;
import java.util.Map;

/** Applies an integration's registered source-address and partner-signature contract. */
public interface InboundRequestVerifier {

    String integrationCode();

    boolean verify(
            IntegrationExecutionContext context,
            String sourceAddress,
            Map<String, List<String>> headers,
            byte[] requestBody);
}
