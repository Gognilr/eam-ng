package com.plant.eam.org.api;

import java.util.UUID;

/** Minimum personnel identity fields required by authorized offline terminal credentials. */
public record PersonSyncRef(
        UUID id, String employeeNo, String name, UUID orgUnitId, String status) {}
