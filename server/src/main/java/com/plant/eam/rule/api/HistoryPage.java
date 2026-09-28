package com.plant.eam.rule.api;

import java.util.List;

/** 一页历史事实和下一页游标。 */
public record HistoryPage(List<HistoricalFact> items, HistoryCursor nextCursor) {
    public HistoryPage {
        items = List.copyOf(items);
    }
}
