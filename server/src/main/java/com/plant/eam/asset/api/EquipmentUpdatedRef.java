package com.plant.eam.asset.api;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.UUID;

/** 保存回执不附加设备详情查看授权。 */
@Schema(requiredProperties = {"equipmentId", "version"})
public record EquipmentUpdatedRef(UUID equipmentId, int version) {}
