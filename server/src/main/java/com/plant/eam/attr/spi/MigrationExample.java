package com.plant.eam.attr.spi;

import tools.jackson.databind.JsonNode;

public record MigrationExample(String from, String to, JsonNode fromValue, JsonNode toValue) {}
