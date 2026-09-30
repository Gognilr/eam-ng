package com.plant.eam.sync.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.plant.eam.common.module.SyncDatasetProvider;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("按全局序号合并数据行和删除标记分页")
class SyncDatasetPageMergerTest {

    @Test
    @DisplayName("数据行和墓碑共同计入 1000 项上限，截断游标停在最后返回项")
    void incrementalPageMergesRowsAndTombstonesBeforeApplyingLimit() {
        List<SyncDatasetProvider.Row> sourceRows = new ArrayList<>();
        for (int sequence = 1; sequence <= 700; sequence++) {
            sourceRows.add(row(sequence));
        }
        List<SyncDatasetPageMerger.Tombstone> tombstones = new ArrayList<>();
        for (int sequence = 701; sequence <= 1100; sequence++) {
            tombstones.add(tombstone(sequence));
        }
        SyncDatasetProvider.Page sourcePage = page(sourceRows, 1200L, true, List.of());

        SyncDatasetPageMerger.Result result =
                SyncDatasetPageMerger.mergeIncremental(sourcePage, tombstones, 0L, 1000);

        assertThat(result.rows()).hasSize(700);
        assertThat(result.deletes()).hasSize(300);
        assertThat(result.cursor()).isEqualTo(1000L);
        assertThat(result.hasMore()).isTrue();
        assertThat(result.rows().getLast().syncSeq()).isEqualTo(700L);
        assertThat(result.deletes().getLast()).isEqualTo(id(1000));
    }

    @Test
    @DisplayName("未截断页游标可前进到源模块已扫描高水位")
    void completeIncrementalPageAdvancesToSourceHighWatermark() {
        SyncDatasetProvider.Page sourcePage = page(List.of(row(8), row(13)), 20L, false, List.of());

        SyncDatasetPageMerger.Result result =
                SyncDatasetPageMerger.mergeIncremental(
                        sourcePage, List.of(tombstone(10)), 5L, 1000);

        assertThat(result.rows())
                .extracting(SyncDatasetProvider.Row::syncSeq)
                .containsExactly(8L, 13L);
        assertThat(result.deletes()).containsExactly(id(10));
        assertThat(result.cursor()).isEqualTo(20L);
        assertThat(result.hasMore()).isFalse();
    }

    @Test
    @DisplayName("增量提供方不能代替 SYNC 返回删除编号")
    void incrementalProviderDeletesAreRejected() {
        SyncDatasetProvider.Page sourcePage = page(List.of(row(8)), 10L, false, List.of(id(9)));

        assertThatThrownBy(
                        () ->
                                SyncDatasetPageMerger.mergeIncremental(
                                        sourcePage, List.of(), 5L, 1000))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private static SyncDatasetProvider.Page page(
            List<SyncDatasetProvider.Row> rows, Long cursor, boolean hasMore, List<UUID> deletes) {
        return new SyncDatasetProvider.Page(rows, deletes, cursor, hasMore, true);
    }

    private static SyncDatasetProvider.Row row(long syncSeq) {
        return new SyncDatasetProvider.Row(id(syncSeq), 1L, syncSeq, Map.of("label", "row"));
    }

    private static SyncDatasetPageMerger.Tombstone tombstone(long syncSeq) {
        return new SyncDatasetPageMerger.Tombstone(id(syncSeq), syncSeq);
    }

    private static UUID id(long value) {
        return new UUID(0, value);
    }
}
