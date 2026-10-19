package com.plant.eam.print.spi;

import java.util.UUID;
import tools.jackson.databind.JsonNode;

/** 提供方仍须校验业务范围并脱敏；框架先校验对象级读权限。 */
public interface PrintDataProvider {
    String docType();

    JsonNode model(UUID docId);
}
