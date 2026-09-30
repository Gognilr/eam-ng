package com.plant.eam.search.api;

import java.time.OffsetDateTime;
import java.util.*;

public record SearchPage(List<Hit> items, long total, int page, int size) {
    public record Hit(
            String docType,
            UUID docId,
            String title,
            String snippet,
            String highlightedSnippet,
            OffsetDateTime sourceUpdatedAt) {}
}
