package com.plant.eam.asset.api;

import java.util.List;
import java.util.UUID;

/** 分类部位字典：读取继承所属分类的可信身份和实时数据范围。 */
public interface ClassPartApi {
    List<ClassPartRef> list(UUID classId);
}
