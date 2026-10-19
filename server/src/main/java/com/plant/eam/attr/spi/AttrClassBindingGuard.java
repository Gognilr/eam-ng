package com.plant.eam.attr.spi;

import java.util.UUID;

/** 分类归属模块提供实时授权和分类行锁；缺失或多个提供方均拒绝复制绑定。 */
public interface AttrClassBindingGuard {
    /** 当前事务内锁定并复核启用子类的写范围。 */
    void lockWritableTarget(UUID classId);

    /** 复核模板查看权限；精确绑定的源子类另须可读，null代表通用模板。 */
    void requireReadableSource(UUID sourceClassId);
}
