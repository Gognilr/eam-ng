package com.plant.eam.search.api;

import java.util.UUID;
import java.util.concurrent.CompletionStage;

public interface SearchAttachmentApi {
    /** 异步提取已授权附件并更新索引；调用方观察完成状态，失败不发布部分索引。 */
    CompletionStage<Void> indexAttachment(SearchDocument metadata, UUID fileId);
}
