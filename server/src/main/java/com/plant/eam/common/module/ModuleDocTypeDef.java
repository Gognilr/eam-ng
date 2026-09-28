package com.plant.eam.common.module;

import java.util.List;

/** Document-type metadata declared by a module. */
public record ModuleDocTypeDef(
        String code,
        String name,
        String moduleCode,
        String table,
        List<String> scopeOrgFields,
        String specialtyField,
        String domainField,
        String defaultNumberRule,
        List<String> attachmentCategoryCodes,
        String routeTemplate) {

    public ModuleDocTypeDef {
        scopeOrgFields = List.copyOf(scopeOrgFields);
        attachmentCategoryCodes = List.copyOf(attachmentCategoryCodes);
    }
}
