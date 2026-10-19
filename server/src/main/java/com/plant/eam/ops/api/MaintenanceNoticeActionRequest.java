package com.plant.eam.ops.api;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

@Schema(name = "MaintenanceNoticeActionRequest")
public record MaintenanceNoticeActionRequest(@NotNull @Min(0) Integer version) {}
