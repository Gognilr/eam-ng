package com.plant.eam.file.api;

import java.util.List;
import tools.jackson.databind.JsonNode;

public record FileCategoryRuleCommand(
        String volumeCode,
        String pathPattern,
        Integer maxSizeMb,
        List<String> allowedTypes,
        Boolean thumbnail,
        Boolean encrypt,
        Integer imageMaxEdge,
        JsonNode retention) {}
