package com.plant.eam.ops.api;

import io.swagger.v3.oas.annotations.media.Schema;

@Schema(name = "CurrentMaintenanceNoticeResponse")
public record CurrentMaintenanceNoticeResponse(
        @Schema(
                        requiredMode = Schema.RequiredMode.REQUIRED,
                        types = {"object", "null"},
                        schemaResolution = Schema.SchemaResolution.INLINE)
                @com.fasterxml.jackson.annotation.JsonInclude(
                        com.fasterxml.jackson.annotation.JsonInclude.Include.ALWAYS)
                MaintenanceNoticeView current) {}
