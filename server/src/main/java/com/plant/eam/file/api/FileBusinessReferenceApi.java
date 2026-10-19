package com.plant.eam.file.api;

import java.util.UUID;

/** Q-496：业务默认附件的纯元数据归属校验与事务绑定，不读取文件字节。 */
public interface FileBusinessReferenceApi {
    UUID requireAttachable(UUID fileId, String docType, UUID docId);

    UUID bind(UUID fileId, String docType, UUID docId);
}
