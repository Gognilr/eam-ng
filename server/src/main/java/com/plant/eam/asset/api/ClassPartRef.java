package com.plant.eam.asset.api;

import java.util.UUID;

public record ClassPartRef(
        UUID id, UUID classId, String code, String name, int sort, boolean enabled, int version) {}
