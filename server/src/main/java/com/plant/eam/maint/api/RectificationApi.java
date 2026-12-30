package com.plant.eam.maint.api;

import java.time.OffsetDateTime;
import java.util.*;

public interface RectificationApi {
    record Transition(UUID source, UUID order, int version, String state, OffsetDateTime at)
            implements com.plant.eam.common.api.DomainEvent {}

    WorkOrderApi.Result draft(
            UUID source,
            int version,
            UUID equipment,
            UUID location,
            OffsetDateTime found,
            String issue,
            String type);

    boolean proven(Transition event);

    default boolean convertedToProject(UUID order, int version) {
        return false;
    }
}
