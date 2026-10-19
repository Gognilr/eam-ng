package com.plant.eam.file.api;

import java.util.List;
import tools.jackson.databind.JsonNode;

public record FileCategoryRuleView(
        String category,
        String volumeCode,
        String pathPattern,
        int maxSizeMb,
        List<String> allowedTypes,
        boolean thumbnail,
        boolean encrypt,
        Integer imageMaxEdge,
        JsonNode retention) {}
