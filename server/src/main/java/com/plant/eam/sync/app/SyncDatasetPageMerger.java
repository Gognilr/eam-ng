package com.plant.eam.sync.app;

import com.plant.eam.common.module.SyncDatasetProvider;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** Merges incremental source rows and SYNC-owned tombstones in global sequence order. */
final class SyncDatasetPageMerger {

    private SyncDatasetPageMerger() {}

    static Result mergeIncremental(
            SyncDatasetProvider.Page sourcePage,
            List<Tombstone> tombstones,
            long requestedCursor,
            int limit) {
        if (sourcePage == null
                || sourcePage.cursor() == null
                || sourcePage.cursor() < requestedCursor
                || requestedCursor < 0
                || limit < 1
                || sourcePage.rows().size() > limit
                || tombstones.size() > limit + 1
                || !sourcePage.deletes().isEmpty()) {
            throw new IllegalArgumentException("增量同步页不符合全局游标契约");
        }

        long highWatermark = sourcePage.cursor();
        List<Entry> entries = new ArrayList<>(sourcePage.rows().size() + tombstones.size());
        Set<Long> sequences = new HashSet<>();
        for (SyncDatasetProvider.Row row : sourcePage.rows()) {
            if (row.syncSeq() <= requestedCursor
                    || row.syncSeq() > highWatermark
                    || !sequences.add(row.syncSeq())) {
                throw new IllegalArgumentException("增量同步行序号不符合游标范围");
            }
            entries.add(new Entry(row.syncSeq(), row, null));
        }
        for (Tombstone tombstone : tombstones) {
            if (tombstone.syncSeq() <= requestedCursor
                    || tombstone.syncSeq() > highWatermark
                    || !sequences.add(tombstone.syncSeq())) {
                throw new IllegalArgumentException("删除标记序号不符合游标范围");
            }
            entries.add(new Entry(tombstone.syncSeq(), null, tombstone.entityId()));
        }
        entries.sort(Comparator.comparingLong(Entry::syncSeq));

        boolean truncated = entries.size() > limit;
        List<Entry> returned = truncated ? entries.subList(0, limit) : entries;
        List<SyncDatasetProvider.Row> rows =
                returned.stream().map(Entry::row).filter(java.util.Objects::nonNull).toList();
        List<UUID> deletes =
                returned.stream().map(Entry::entityId).filter(java.util.Objects::nonNull).toList();
        Long cursor = truncated ? returned.getLast().syncSeq() : highWatermark;
        return new Result(rows, deletes, cursor, truncated || sourcePage.hasMore());
    }

    record Tombstone(UUID entityId, long syncSeq) {}

    record Result(
            List<SyncDatasetProvider.Row> rows, List<UUID> deletes, Long cursor, boolean hasMore) {
        Result {
            rows = List.copyOf(rows);
            deletes = List.copyOf(deletes);
        }
    }

    private record Entry(long syncSeq, SyncDatasetProvider.Row row, UUID entityId) {}
}
