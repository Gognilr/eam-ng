package com.plant.eam.audit.spi;

import java.util.UUID;
import tools.jackson.databind.JsonNode;

/** 业务模块拥有内容；签名时必须锁定对象并验证动作权限/状态。 */
public interface SignableContentProvider {
    String docType();

    void requireSigningAllowed(UUID docId, String purpose);

    JsonNode signableContent(UUID docId, String purpose);
}
