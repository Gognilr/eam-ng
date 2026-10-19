package com.plant.eam.asset.api;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.UUID;

@Schema(requiredProperties = {"equipmentId", "equipCode", "version"})
public record EquipmentCreatedRef(UUID equipmentId, String equipCode, int version) {}
