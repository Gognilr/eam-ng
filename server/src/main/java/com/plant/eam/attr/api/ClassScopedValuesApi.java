package com.plant.eam.attr.api;

import java.util.UUID;
import tools.jackson.databind.JsonNode;

/** Q-519：只承担当前模板完整值校验；归属模块另核对象WRITE和REF/FILE授权。 */
public interface ClassScopedValuesApi {
    /** Q-542：通用参数保存冻结完整当前模板回执，不能只比较校验后的值。 */
    TemplateVersionRef requireFields(UUID classId, UUID expectedVersionId);

    /** Q-516/534：锁定当前模板并证明子表存在，不构造一行值；用于有效空修订。 */
    TemplateVersionRef requireSubtable(UUID classId, UUID expectedVersionId, String code);

    /** Q-538：锁定当前模板并证明专属履历类型存在，返回完整版本回执。 */
    TemplateVersionRef requireRecord(UUID classId, UUID expectedVersionId, String code);

    ClassScopedValuesResult validate(
            UUID classId, UUID expectedVersionId, String scope, String scopeCode, JsonNode values);
}
