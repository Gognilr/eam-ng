package com.plant.eam.common;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;

/** A bounded page request using the shared API defaults. */
public record PageQuery(int page, int size) {

    public static final int DEFAULT_PAGE = 1;
    public static final int DEFAULT_SIZE = 20;
    public static final int MAX_SIZE = 500;

    public PageQuery() {
        this(DEFAULT_PAGE, DEFAULT_SIZE);
    }

    public PageQuery(int page) {
        this(page, DEFAULT_SIZE);
    }

    public PageQuery {
        if (page < 1) {
            throw new IllegalArgumentException("页码必须从 1 开始");
        }
        if (size < 1 || size > MAX_SIZE) {
            throw new IllegalArgumentException("每页条数必须在 1 到 500 之间");
        }
    }

    public Page<?> toMybatisPage() {
        return new Page<>(page, size);
    }
}
