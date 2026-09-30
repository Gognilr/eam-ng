package com.plant.eam.common.imports;

import java.util.List;
import java.util.Map;

/** Module-owned import contract consumed by the imports platform module. */
public interface ImportDef {

    String code();

    String name();

    List<ImportParam> params();

    List<ImportColumn> columns(Map<String, Object> params);

    List<String> uniqueKey();

    List<String> dependsOn();

    default List<String> attachmentCategories() {
        return List.of();
    }

    /** Permission codes that the import center must check before validation and confirmation. */
    List<String> requiredPermissions();

    RowResult validate(ImportRow row, ImportContext context);

    UpsertResult upsert(ImportRow row, ImportContext context);
}
