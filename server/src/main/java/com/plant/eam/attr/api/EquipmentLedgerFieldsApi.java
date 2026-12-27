package com.plant.eam.attr.api;

import java.util.*;

/** W02 仅供资产模块在核实子类和台账 READ 后调用。版本集合只用于服务端约束，不下发。 */
public interface EquipmentLedgerFieldsApi {
    Catalog forClass(UUID classId);

    record Catalog(UUID versionId, List<Field> fields) {
        public Catalog {
            fields = List.copyOf(fields);
        }
    }

    record Field(
            FieldIndexEntry index,
            Map<String, String> options,
            Set<UUID> searchableVersions,
            Set<UUID> listableVersions) {
        public Field {
            options = Collections.unmodifiableMap(new LinkedHashMap<>(options));
            searchableVersions = Set.copyOf(searchableVersions);
            listableVersions = Set.copyOf(listableVersions);
        }
    }
}
