package com.plant.eam.search.spi;

import com.plant.eam.search.api.SearchDocument;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** 一批候选只回查一次来源；当前无权、失效或不存在的对象不得返回。 */
public interface BatchSearchSourceProvider extends SearchSourceProvider {
    Map<UUID, SearchDocument> readableDocuments(UUID actorId, Set<UUID> docIds);

    @Override
    default boolean canRead(UUID actorId, UUID docId) {
        return docId != null && readableDocuments(actorId, Set.of(docId)).containsKey(docId);
    }
}
