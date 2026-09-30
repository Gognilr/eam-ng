package com.plant.eam.ops.api;

import java.time.OffsetDateTime;
import java.util.*;

public record FeedbackView(
        UUID id,
        UUID userId,
        String channel,
        String route,
        String appVersion,
        String description,
        UUID screenshotFileId,
        List<Map<String, Object>> clientLog,
        String status,
        String resolution,
        UUID handledBy,
        OffsetDateTime createdAt,
        int version,
        List<Action> availableActions) {
    @io.swagger.v3.oas.annotations.media.Schema(name = "FeedbackActionInfo")
    public record Action(String code, String label) {}
}
