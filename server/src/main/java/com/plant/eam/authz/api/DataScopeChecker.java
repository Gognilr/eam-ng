package com.plant.eam.authz.api;

import java.util.UUID;

public interface DataScopeChecker {
    /** 多引用探测使用，不抛出范围外 404；未实现的提供方默认拒绝。 */
    default boolean canRead(String docType, UUID docId) {
        return false;
    }

    void requireRead(String docType, UUID docId);

    void requireWrite(String docType, UUID docId);
}
