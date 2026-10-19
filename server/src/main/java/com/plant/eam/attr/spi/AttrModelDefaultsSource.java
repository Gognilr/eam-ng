package com.plant.eam.attr.spi;

import java.util.UUID;
import tools.jackson.databind.JsonNode;

/** Q-493：写事务首次读取的原型号快照，不接受HTTP提供的历史值。 */
public record AttrModelDefaultsSource(
        UUID actorId,
        UUID modelId,
        UUID classId,
        boolean creation,
        UUID previousTemplateVersionId,
        JsonNode previousValues) {
    public AttrModelDefaultsSource {
        previousValues = previousValues == null ? null : previousValues.deepCopy();
    }

    @Override
    public JsonNode previousValues() {
        return previousValues == null ? null : previousValues.deepCopy();
    }
}
