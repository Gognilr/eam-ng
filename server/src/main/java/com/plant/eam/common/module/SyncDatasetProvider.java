package com.plant.eam.common.module;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Source-module capability for scope-filtered incremental or windowed mobile data. */
public interface SyncDatasetProvider {

    String moduleCode();

    String datasetCode();

    /**
     * Scans rows in sync_seq order after cursor and through globalHighWatermark. If more rows
     * remain within that bound, cursor is the last returned row sequence and hasMore is true;
     * otherwise cursor equals globalHighWatermark and hasMore is false.
     */
    Page pullIncremental(
            SyncExecutionContext context, long cursor, long globalHighWatermark, int limit);

    Page pullWindowed(SyncExecutionContext context, List<LocalVersion> localItems, int limit);

    record LocalVersion(UUID id, long version) {}

    record Row(UUID id, long version, long syncSeq, Map<String, Object> fields) {
        public Row {
            fields = java.util.Collections.unmodifiableMap(new java.util.LinkedHashMap<>(fields));
        }
    }

    record Page(
            List<Row> rows,
            List<UUID> deletes,
            Long cursor,
            boolean hasMore,
            boolean scopeVerified) {
        public Page {
            rows = List.copyOf(rows);
            deletes = List.copyOf(deletes);
        }
    }
}
