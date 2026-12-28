package com.plant.eam.attr.api;

import java.util.*;
import tools.jackson.databind.JsonNode;

/** 仅供已核权的资产质量统计及固定日结读取原版定义，不公开模板浏览接口。 */
public interface EquipmentQualityApi {
    Optional<JsonNode> originalFields(UUID classId, UUID versionId);
}
