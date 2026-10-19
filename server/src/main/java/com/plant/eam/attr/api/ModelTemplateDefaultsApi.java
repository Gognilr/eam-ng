package com.plant.eam.attr.api;

import java.util.UUID;
import tools.jackson.databind.JsonNode;

/** Q-493：型号保存专用入口；ID由保存服务提供，旧值只能由拥有方SPI读取。 */
public interface ModelTemplateDefaultsApi {
    ClassTemplateDefaultsResult validateForModel(
            UUID modelId, UUID classId, UUID versionId, JsonNode values, boolean creation);

    /** Q-496：型号写入后、审计前绑定本事务已验证的默认附件。 */
    void bindForModel(UUID modelId);
}
