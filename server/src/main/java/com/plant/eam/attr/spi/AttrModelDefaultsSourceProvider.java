package com.plant.eam.attr.spi;

import java.util.UUID;

/** 保存方拥有原值与锁；每次复核当前身份、型号归属及分类写范围。 */
public interface AttrModelDefaultsSourceProvider {
    AttrModelDefaultsSource capture(UUID modelId, UUID classId, boolean creation);

    void requireCurrent(AttrModelDefaultsSource source);
}
