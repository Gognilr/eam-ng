package com.plant.eam.integration.api;

import tools.jackson.databind.JsonNode;

public record IntegrationConnectionResult(boolean success, JsonNode summary) {}
