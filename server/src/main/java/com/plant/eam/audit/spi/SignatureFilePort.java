package com.plant.eam.audit.spi;

import java.util.UUID;

/** 文件模块验证当前上传人、类别、PNG及笔迹结构，保留不可变文件证据。 */
public interface SignatureFilePort {
    Ink bindLive(UUID imageId, UUID dataId, String docType, UUID docId);

    Ink bindSample(UUID imageId, UUID personId, String docType, UUID docId);

    String inkHash(UUID dataId);

    void bindOwnSample(UUID imageId, UUID personId);

    record Ink(UUID imageId, UUID dataId, String sha256) {}
}
