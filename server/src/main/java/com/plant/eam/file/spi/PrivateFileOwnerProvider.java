package com.plant.eam.file.spi;

import java.util.UUID;

/** 平台私有任务所属模块提供当前操作人的对象级权限，不访问文件表。 */
public interface PrivateFileOwnerProvider {
    String docType();

    boolean canAccess(UUID actorId, UUID ownerId);

    /** 在原任务权限校验通过后，复核文件所含业务对象是否已有不可读项。 */
    default boolean blocksRead(UUID actorId, UUID ownerId) {
        return false;
    }
}
