package com.plant.eam.asset.api;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.UUID;

/** 父设备版本与事件自身版本分开返回，后续录入不依赖客户端猜测版本。 */
@Schema(requiredProperties = {"equipmentId", "version", "event"})
public record EquipmentEventCreatedRef(UUID equipmentId, int version, EquipmentEventRef event) {}
