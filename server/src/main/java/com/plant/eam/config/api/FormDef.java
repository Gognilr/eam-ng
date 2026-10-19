package com.plant.eam.config.api;

import java.util.List;

/** 由业务模块声明的可配置表单及字段约束。 */
public record FormDef(String code, String docType, List<FormFieldDef> fields) {
    public FormDef {
        fields = List.copyOf(fields);
    }
}
