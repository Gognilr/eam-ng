package com.plant.eam.search.spi;

import com.plant.eam.search.api.SearchDocument;
import com.plant.eam.search.api.SearchGroup;
import java.util.*;

/** 快照由来源模块生成；canRead 必须包含实时对象范围及发布范围校验。 */
public interface SearchSourceProvider {
    String docType();

    SearchGroup group();

    Collection<SearchDocument> documents();

    boolean canRead(UUID actorId, UUID docId);

    /** 返回本来源负责的文档详情本站路由；未配置或当前不支持时返回空。 */
    Optional<String> detailRoute(UUID docId);
}
