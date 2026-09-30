package com.plant.eam.ops.api;

import java.util.*;

public record FeedbackCommand(
        String channel,
        UUID deviceId,
        String route,
        String appVersion,
        String description,
        UUID screenshotFileId,
        List<Map<String, Object>> clientLog) {}
