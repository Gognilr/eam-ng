package com.plant.eam.lifecycle.api;

import java.util.List;

public record DocTypeView(
        String code,
        String moduleCode,
        String name,
        String tableName,
        List<String> scopeOrgFields,
        String specialtyField,
        String domainField,
        String numberRuleCode,
        String extTemplateCode,
        String routeTemplate,
        List<String> attachmentCategoryCodes,
        boolean deprecated) {
    public DocTypeView {
        scopeOrgFields = List.copyOf(scopeOrgFields);
        attachmentCategoryCodes = List.copyOf(attachmentCategoryCodes);
    }
}
