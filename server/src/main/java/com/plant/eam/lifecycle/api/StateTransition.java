package com.plant.eam.lifecycle.api;

public record StateTransition(
        String event,
        String targetState,
        String actionCode,
        String actionName,
        String permissionCode,
        boolean requiresComment) {}
