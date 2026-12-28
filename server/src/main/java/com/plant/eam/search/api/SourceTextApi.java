package com.plant.eam.search.api;

import java.util.UUID;

/** 仅限当前可读的已绑定原件，保留解析器的类型、大小和嵌套限制。 */
public interface SourceTextApi {
    String extract(UUID fileId);
}
