package com.plant.eam.attr.spi;

import java.util.UUID;

/** 规格：Q-483。权限归属模块提供新精确模板创建的实时维护权限复核。 */
public interface AttrTemplatePermissionGuard {
    /** 核验当前可信身份与sys:attr:edit，返回实际核验身份；任何拒绝须抛出业务异常。 */
    UUID requireEditor(UUID actor);
}
