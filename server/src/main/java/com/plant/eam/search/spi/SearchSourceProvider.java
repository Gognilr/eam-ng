package com.plant.eam.search.spi;

import com.plant.eam.search.api.SearchDocument;
import java.util.*;

/** 快照由来源模块生成；canRead 必须包含实时对象范围及发布范围校验。 */
public interface SearchSourceProvider {
    String docType();

    Collection<SearchDocument> documents();

    boolean canRead(UUID actorId, UUID docId);
}
