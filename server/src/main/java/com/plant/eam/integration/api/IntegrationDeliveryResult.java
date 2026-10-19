package com.plant.eam.integration.api;

import tools.jackson.databind.JsonNode;

public record IntegrationDeliveryResult(
        boolean success, JsonNode requestSummary, JsonNode responseSummary, Integer httpStatus) {}
