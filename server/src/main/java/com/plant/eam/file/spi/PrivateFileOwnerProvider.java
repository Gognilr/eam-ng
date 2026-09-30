package com.plant.eam.file.spi;

import java.util.UUID;

/** 平台私有任务所属模块提供当前操作人的对象级权限，不访问文件表。 */
public interface PrivateFileOwnerProvider {
    String docType();

    boolean canAccess(UUID actorId, UUID ownerId);
}
