package com.plant.eam.ops.api;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.OffsetDateTime;

@Schema(name = "MaintenanceNoticeCreateRequest")
public record MaintenanceNoticeCreateRequest(
        @NotBlank @Size(max = 100) String title,
        @NotNull OffsetDateTime plannedStartAt,
        OffsetDateTime expectedEndAt,
        @NotBlank @Size(max = 1000) String expectedImpact,
        @NotBlank @Size(max = 1000) String securityNote) {}
