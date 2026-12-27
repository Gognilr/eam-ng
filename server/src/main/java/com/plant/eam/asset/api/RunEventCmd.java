package com.plant.eam.asset.api;

import java.time.OffsetDateTime;
import java.util.UUID;

/** 原业务动作号与设备共同防重，主备切换的两台实物可共用同一动作号。 */
public record RunEventCmd(
        UUID equipmentId,
        Integer version,
        RunEventType eventType,
        OffsetDateTime occurredAt,
        RunEventSource source,
        String sourceDocType,
        UUID sourceDocId,
        UUID sourceActionId,
        OffsetDateTime deviceTime,
        String remark) {}
