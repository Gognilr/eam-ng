package com.plant.eam.search.app;

import static org.assertj.core.api.Assertions.assertThat;

import com.plant.eam.search.api.SearchDocument;
import com.plant.eam.search.api.SearchGroup;
import com.plant.eam.search.spi.SearchSourceProvider;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class SearchDetailRouteContractTest {
    private static final UUID DOCUMENT_ID = UUID.fromString("018f0f0f-0000-7000-8000-000000000001");

    @Test
    @DisplayName("搜索详情路由只从唯一来源提供方取得本站路由")
    void onlyUniqueSourceProviderMaySupplyLocalDetailRoute() {
        var provider = new RouteProvider("DOC", Optional.of("/docs/" + DOCUMENT_ID));

        assertThat(SearchService.detailRoute(List.of(provider), "DOC", DOCUMENT_ID))
                .contains("/docs/" + DOCUMENT_ID);
        assertThat(SearchService.detailRoute(List.of(), "DOC", DOCUMENT_ID)).isEmpty();
        assertThat(
                        SearchService.detailRoute(
                                List.of(new RouteProvider("DOC", Optional.empty())),
                                "DOC",
                                DOCUMENT_ID))
                .isEmpty();
        assertThat(SearchService.detailRoute(List.of(provider, provider), "DOC", DOCUMENT_ID))
                .isEmpty();
        assertThat(
                        SearchService.detailRoute(
                                List.of(
                                        new RouteProvider(
                                                "DOC", Optional.of("https://outside/docs"))),
                                "DOC",
                                DOCUMENT_ID))
                .isEmpty();
        assertThat(
                        SearchService.detailRoute(
                                List.of(new RouteProvider("DOC", Optional.of("//outside/docs"))),
                                "DOC",
                                DOCUMENT_ID))
                .isEmpty();
        assertThat(
                        SearchService.detailRoute(
                                List.of(new RouteProvider("DOC", Optional.of("/docs\\outside"))),
                                "DOC",
                                DOCUMENT_ID))
                .isEmpty();
    }

    private record RouteProvider(String docType, Optional<String> route)
            implements SearchSourceProvider {
        @Override
        public SearchGroup group() {
            return SearchGroup.RECORD;
        }

        @Override
        public Collection<SearchDocument> documents() {
            return List.of();
        }

        @Override
        public boolean canRead(UUID actorId, UUID docId) {
            return true;
        }

        @Override
        public Optional<String> detailRoute(UUID docId) {
            return route;
        }
    }
}
