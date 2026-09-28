package com.plant.eam.config.api;

import java.util.List;
import java.util.Optional;

/** 配置字典的只读模块接口。 */
public interface DictionaryApi {
    List<DictionaryTypeView> all();

    Optional<DictionaryItemView> item(String typeCode, String itemCode);
}
