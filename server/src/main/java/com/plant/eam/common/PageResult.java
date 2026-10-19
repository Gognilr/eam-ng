package com.plant.eam.common;

import com.baomidou.mybatisplus.core.metadata.IPage;
import java.util.List;

/** The standard paged API response described in 04-接口设计规范. */
public record PageResult<T>(List<T> items, long total, long page, long size) {

    public PageResult {
        items = List.copyOf(items);
    }

    public static <T> PageResult<T> from(IPage<T> source) {
        return new PageResult<>(
                source.getRecords(), source.getTotal(), source.getCurrent(), source.getSize());
    }
}
