package com.plant.eam.audit.spi;

import java.util.*;

/** 数据所属模块负责带范围行锁与参数绑定更新，不允许跨模块表操作。 */
public interface TrackedMapper<T> {
    T lock(UUID id);

    boolean update(UUID id, T value);

    Map<String, Object> fields(T value);
}
