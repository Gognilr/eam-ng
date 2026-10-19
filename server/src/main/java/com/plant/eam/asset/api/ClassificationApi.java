package com.plant.eam.asset.api;

import java.util.List;
import java.util.UUID;

/** 用户分类查询边界：所有方法要求可信登录、查看权限和实时范围。 */
public interface ClassificationApi {
    List<ClassificationRef> tree(UUID parentId);

    ClassificationRef get(UUID id);
}
