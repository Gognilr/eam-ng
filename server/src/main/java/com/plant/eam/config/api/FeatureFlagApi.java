package com.plant.eam.config.api;

public interface FeatureFlagApi {
    boolean enabled(String code);

    /** 在写事务内锁到本次办理完成。 */
    default boolean enabledForWrite(String code) {
        return false;
    }

    default long enabledVersion(String code) {
        return -1;
    }

    default long lockVersion(String code) {
        throw new UnsupportedOperationException();
    }
}
