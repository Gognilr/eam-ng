package com.plant.eam.config.api;

import java.util.List;
import java.util.Optional;

/** 配置字典的只读模块接口。 */
public interface DictionaryApi {
    List<DictionaryTypeView> all();

    Optional<DictionaryItemView> item(String typeCode, String itemCode);

    /** Q-458：实际事务内锁定字典项并核启用；仅配置归属模块访问表。 */
    DictionaryItemView requireEnabledForReference(String typeCode, String itemCode);
}
