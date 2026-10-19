package com.plant.eam.attr.api;

import tools.jackson.databind.JsonNode;

public record AttrMigrationExample(String from, String to, JsonNode fromValue, JsonNode toValue) {}
