package com.plant.eam.asset.api;

import io.swagger.v3.oas.annotations.media.Schema;

public record EquipmentStatusChangeRequest(
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, minimum = "0") Integer version,
        @Schema(
                        requiredMode = Schema.RequiredMode.REQUIRED,
                        description = "使用动作接受使用状态，技术动作接受技术状况；审批保留使用状态返回409",
                        allowableValues = {
                            "RUNNING",
                            "STANDBY",
                            "UNDER_REPAIR",
                            "OUTSOURCED",
                            "IDLE",
                            "SEALED",
                            "PENDING_SCRAP",
                            "SCRAPPED",
                            "GOOD",
                            "DEFECTIVE",
                            "BAD"
                        })
                String status,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, minLength = 1, maxLength = 300)
                String reason) {}
