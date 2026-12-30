package com.plant.eam.config.api;

import java.util.List;

public record SwitchOption(
        String code,
        String name,
        boolean enabled,
        long version,
        String condition,
        String impact,
        String blocked,
        List<String> availableActions) {}
