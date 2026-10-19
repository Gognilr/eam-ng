package com.plant.eam.audit.api;

import com.plant.eam.audit.spi.TrackedMapper;
import java.util.List;
import java.util.UUID;

/** 字段追踪的跨模块契约，更新与历史追加共用调用事务。 */
public interface ChangeHistoryApi {
    <T> void updateTracked(TrackedMapper<T> mapper, UUID id, T value, String source, String reason);

    List<ChangeHistoryView> history(String entityType, UUID entityId);
}
