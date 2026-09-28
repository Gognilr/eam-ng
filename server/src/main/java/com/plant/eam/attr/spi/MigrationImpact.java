package com.plant.eam.attr.spi;

import java.util.List;

public record MigrationImpact(int affectedCount, List<MigrationExample> examples) {
    public MigrationImpact {
        if (affectedCount < 0) {
            throw new IllegalArgumentException("受影响数据条数不能为负数");
        }
        examples = List.copyOf(examples);
        if (examples.size() > 1) {
            throw new IllegalArgumentException("迁移预览最多返回一个字段样例");
        }
    }
}
