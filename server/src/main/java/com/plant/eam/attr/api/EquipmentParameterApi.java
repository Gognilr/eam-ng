package com.plant.eam.attr.api;

import java.util.*;

/** Q-682：限已核权的设备根参数，三项输入均取自同一设备行。引用须由资产模块另行核权。 */
public interface EquipmentParameterApi {
    Optional<List<Field>> read(UUID classId, UUID versionId, String storedJson);

    enum Reference {
        REF_EQUIPMENT,
        REF_LOCATION,
        REF_ORG,
        REF_PERSON,
        FILE
    }

    record Field(
            String groupName,
            String name,
            String unit,
            List<String> values,
            Reference reference,
            List<UUID> ids) {
        public Field {
            values = List.copyOf(values);
            ids = List.copyOf(ids);
        }
    }
}
