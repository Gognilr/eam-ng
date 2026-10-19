package com.plant.eam.asset.app;

import com.plant.eam.asset.api.EquipmentEventRef;
import java.sql.*;
import java.time.OffsetDateTime;
import java.util.*;
import tools.jackson.databind.ObjectMapper;

/** Q-514：同一自有事件映射用于时间线与命令回读，保留原字段。 */
final class EquipmentEventRows {
    private EquipmentEventRows() {}

    static EquipmentEventRef read(ResultSet rs, ObjectMapper mapper) throws SQLException {
        String json = rs.getString("attrs");
        return new EquipmentEventRef(
                rs.getObject("id", UUID.class),
                rs.getObject("equipment_id", UUID.class),
                rs.getObject("location_id", UUID.class),
                rs.getString("event_type"),
                rs.getString("record_type_code"),
                rs.getObject("occurred_at", OffsetDateTime.class),
                rs.getString("title"),
                rs.getString("description"),
                json == null ? null : mapper.readTree(json),
                rs.getObject("attr_version_id", UUID.class),
                rs.getString("source_doc_type"),
                rs.getObject("source_doc_id", UUID.class),
                rs.getString("source_doc_no"),
                rs.getObject("operator_id", UUID.class),
                rs.getString("operator_name"),
                rs.getBoolean("voided"),
                rs.getString("void_reason"),
                rs.getInt("version"),
                rs.getObject("created_at", OffsetDateTime.class),
                rs.getObject("created_by", UUID.class),
                rs.getObject("updated_at", OffsetDateTime.class),
                rs.getObject("updated_by", UUID.class),
                List.of());
    }
}
