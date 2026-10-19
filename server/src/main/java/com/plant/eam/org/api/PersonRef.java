package com.plant.eam.org.api;

import java.util.UUID;

public record PersonRef(UUID id, String name, UUID orgUnitId, String status) {}
