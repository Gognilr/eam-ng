package com.plant.eam.audit.api;

import java.lang.annotation.*;

/** 声明关键字段及脱敏字段；数据所属模块实施范围和原值读取。 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
public @interface TrackChanges {
    String entityType();

    String docType();

    String[] fields();

    String[] sensitiveFields() default {};
}
