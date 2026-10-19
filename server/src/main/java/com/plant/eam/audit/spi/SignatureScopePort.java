package com.plant.eam.audit.spi;

import java.util.UUID;

/** 权限模块实现对象级范围校验；未知对象/范围外统一 404。 */
public interface SignatureScopePort {
    void requireRead(String docType, UUID docId);

    void requireWrite(String docType, UUID docId);

    void requireEntityRead(String entityType, UUID entityId);
}
