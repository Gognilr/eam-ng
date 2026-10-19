package com.plant.eam.attr.api;

import java.util.UUID;

/** Q-467：新型号引用的当前适用版本校验，调用者必须拥有业务事务。 */
public interface ClassTemplateReferenceApi {
    TemplateVersionRef requireCurrent(UUID classId, UUID versionId);
}
