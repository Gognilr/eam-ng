package com.plant.eam.audit.spi;

import java.util.UUID;

/** 组织模块保存本人签名样引用；仅由已认证本人流程调用。 */
public interface SignatureSamplePort {
    UUID current(UUID personId);

    void replace(UUID personId, UUID imageId);
}
