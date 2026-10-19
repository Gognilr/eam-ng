package com.plant.eam.attr.api;

import java.util.UUID;

/** Q-450/Q-451：从已发布设备模板复制独立子类模板，保留源绑定和源版本。 */
public interface ClassTemplateBindingApi {
    TemplateVersionRef copyPublished(UUID sourceTemplateId, long sourceVersion, UUID classId);
}
