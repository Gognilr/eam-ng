package com.plant.eam.feature.api;

/** 当前写事务内核对并锁定开关，与停用提交串行。 */
public interface FeatureGuardApi {
    boolean enabledForWrite(String code);
}
