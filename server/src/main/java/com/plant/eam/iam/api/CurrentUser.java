package com.plant.eam.iam.api;

import java.util.List;
import java.util.UUID;

public record CurrentUser(
        UUID id,
        String username,
        UUID personId,
        UUID orgUnitId,
        boolean mustChangePassword,
        List<String> permissions) {}
