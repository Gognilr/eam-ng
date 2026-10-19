package com.plant.eam.search.api;

public interface SearchIndexApi {
    void upsert(SearchDocument document);
}
