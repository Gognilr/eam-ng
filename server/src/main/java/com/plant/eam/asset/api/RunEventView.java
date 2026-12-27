package com.plant.eam.asset.api;

import static io.swagger.v3.oas.annotations.media.Schema.RequiredMode.REQUIRED;

import com.plant.eam.lifecycle.api.ActionInfo;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

/** 原件与当前状态。来源编号只用于追溯，不授予来源单据读取权。 */
public record RunEventView(
        @Schema(requiredMode = REQUIRED) UUID id,
        @Schema(requiredMode = REQUIRED) UUID equipmentId,
        @Schema(requiredMode = REQUIRED) int equipmentVersion,
        @Schema(requiredMode = REQUIRED) int version,
        @Schema(requiredMode = REQUIRED) RunEventType eventType,
        @Schema(requiredMode = REQUIRED) OffsetDateTime occurredAt,
        @Schema(requiredMode = REQUIRED) RunEventSource source,
        String sourceDocType,
        UUID sourceDocId,
        OffsetDateTime deviceTime,
        @Schema(requiredMode = REQUIRED) OffsetDateTime recordedAt,
        String remark,
        @Schema(requiredMode = REQUIRED) boolean voided,
        String voidReason,
        OffsetDateTime voidedAt,
        @Schema(requiredMode = REQUIRED) boolean needsReview,
        @Schema(requiredMode = REQUIRED) List<ActionInfo> availableActions) {}
