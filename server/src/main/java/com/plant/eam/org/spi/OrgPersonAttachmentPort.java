package com.plant.eam.org.spi;

import java.util.UUID;

/** 由文件模块替换人员照片和签名样本引用。 */
public interface OrgPersonAttachmentPort {
    void replace(UUID personId, UUID photoFileId, UUID signatureSampleFileId);
}
