package com.plant.eam.attr.spi;

import java.util.UUID;

/** 分类归属模块提供型号引用授权和有效叶分类锁；不返回业务数据。 */
public interface AttrClassReferenceGuard {
    void lockWritableTarget(UUID classId);
}
