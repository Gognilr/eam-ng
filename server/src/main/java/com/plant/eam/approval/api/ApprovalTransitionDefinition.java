package com.plant.eam.approval.api;

import tools.jackson.databind.JsonNode;

public record ApprovalTransitionDefinition(String nextNodeCode, JsonNode condition) {}
