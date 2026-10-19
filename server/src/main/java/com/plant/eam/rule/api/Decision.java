package com.plant.eam.rule.api;

import java.util.List;
import java.util.Map;
import java.util.UUID;

public record Decision(
        UUID versionId,
        List<UUID> matchedRowIds,
        Map<String, Object> outputs,
        Map<String, Object> trace) {}
