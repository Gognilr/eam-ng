package com.plant.eam.file.api;

import java.util.Map;
import java.util.UUID;

/** Q-692 核对原始分片摘要和文件归属。仅校验，读取及实际绑定仍经原文件接口。 */
public interface VerificationPhotoApi {
    /** 在当前写事务内锁住本人本机尚未绑定的铭牌照片。 */
    boolean temporary(UUID fileId, String sha256);

    /** 仅核实指定原件的完整引用集，调用方仍须实时核实该单据可见性。 */
    boolean bound(UUID document, UUID uploader, UUID device, Map<UUID, String> expected);
}
