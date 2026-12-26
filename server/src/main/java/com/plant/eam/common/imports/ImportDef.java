package com.plant.eam.common.imports;

import java.util.List;
import java.util.Map;

/** Module-owned import contract consumed by the imports platform module. */
public interface ImportDef {

    String code();

    record IssuePosition(String sheet, int row) {}

    /** 当前请求可用的对象范围和行提示，不写入错误表或工作簿。 */
    record Review(boolean readable, Map<IssuePosition, String> notes) {
        public Review {
            notes = Map.copyOf(notes);
        }
    }

    default Review review(java.util.UUID actor, java.util.UUID job, String sourceHash) {
        return new Review(true, Map.of());
    }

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

    /** 每次预检及每个确认事务按当前主体重新建立只读工作簿引用。 */
    default Map<String, Object> prepareReferences(List<ImportRow> rows, ImportContext context) {
        return Map.of();
    }

    /** 由定义给出规范化键，全工作簿内重复的所有行均禁止提交。 */
    default List<String> duplicateKeys(ImportRow row, ImportContext context) {
        return List.of();
    }

    RowResult validate(ImportRow row, ImportContext context);

    default boolean supportsMasterReview() {
        return false;
    }

    default java.util.List<java.util.UUID> masterReview(
            List<ImportRow> rows, ImportContext context, boolean submit) {
        throw new UnsupportedOperationException();
    }

    UpsertResult upsert(ImportRow row, ImportContext context);

    /** 只在同一个确认事务中使用。定义可捕获本次锁定并校验的命令，不重复按自然键解析目标。 */
    record PreparedWrite(RowResult checked, java.util.function.Supplier<UpsertResult> write) {}

    default PreparedWrite prepareWrite(ImportRow row, ImportContext context) {
        return new PreparedWrite(validate(row, context), () -> upsert(row, context));
    }
}
