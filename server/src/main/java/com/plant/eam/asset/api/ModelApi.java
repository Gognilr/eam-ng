package com.plant.eam.asset.api;

import com.plant.eam.common.PageResult;
import java.util.UUID;

/** Q-465：读取始终要求可信身份、型号权限和所属分类实时范围。 */
public interface ModelApi {
    ModelView get(UUID id);

    PageResult<ModelView> list(UUID classId, int page, int size);
}
