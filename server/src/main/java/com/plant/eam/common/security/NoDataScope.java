package com.plant.eam.common.security;

import java.lang.annotation.*;

/** 02 3.10：理由元数据，不提供放行逻辑或替代对象范围校验。 */
@Target({ElementType.TYPE, ElementType.METHOD})
@Retention(RetentionPolicy.RUNTIME)
public @interface NoDataScope {
    String reason();
}
