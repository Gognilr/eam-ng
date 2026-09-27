package com.plant.eam.notify.api;

import java.time.OffsetDateTime;
import java.util.Map;
import java.util.UUID;

public record NotifyStreamEvent(
        String type, UUID id, OffsetDateTime at, Map<String, Object> payload) {}
