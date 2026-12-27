package com.plant.eam.inspection.app;

import static com.plant.eam.inspection.api.InspectionModel.*;
import static com.plant.eam.inspection.app.InspectionAccess.*;

import com.plant.eam.common.*;
import com.plant.eam.common.security.*;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.*;
import org.springframework.stereotype.*;

import tools.jackson.databind.ObjectMapper;

import java.sql.*;
import java.time.*;
import java.util.*;

@Component
@NoDataScope(reason = "子项只随已核 ASSET_CLASS 或 EQUIPMENT 父键读取。订阅限建档证明内的设备，写入按父键、版本和来源限定")
class CheckItemStore {
    private final JdbcTemplate db;
    private final NamedParameterJdbcTemplate write;
    private final ObjectMapper json;
    private final Ids ids;

    CheckItemStore(JdbcTemplate db, ObjectMapper json, Ids ids) {
        this.db = db;
        this.write = new NamedParameterJdbcTemplate(db);
        this.json = json;
        this.ids = ids;
    }

    List<CheckItem> standards(UUID id) {
        return db.query(
                "select * from inspection.class_std_item where class_id=? order by sort,code,id",
                (rs, n) -> item(rs, true),
                id);
    }

    List<CheckItem> local(UUID id) {
        return db.query(
                "select * from inspection.equip_check_item where equipment_id=? order by"
                    + " sort,code,id",
                (rs, n) -> item(rs, false),
                id);
    }

    static CheckItem get(List<CheckItem> items, UUID id) {
        return items.stream()
                .filter(i -> i.id().equals(id))
                .findFirst()
                .orElseThrow(InspectionAccess::missing);
    }

    private static <T extends Enum<T>> T optional(String code, Class<T> type) {
        return code == null ? null : Enum.valueOf(type, code);
    }

    private CheckItem item(ResultSet r, boolean standard) throws SQLException {
        var state = (String[]) r.getArray("applicable_states").getArray();
        var def =
                new CheckDefinition(
                        r.getString("code"),
                        r.getString("name"),
                        Layer.valueOf(r.getString("layer")),
                        CheckType.valueOf(r.getString("item_type")),
                        List.of(json.readValue(r.getString("points"), MeasuringPoint[].class)),
                        r.getString("unit_code"),
                        r.getBigDecimal("warn_low"),
                        r.getBigDecimal("warn_high"),
                        r.getBigDecimal("alarm_low"),
                        r.getBigDecimal("alarm_high"),
                        optional(r.getString("count_level"), Severity.class),
                        List.of(json.readValue(r.getString("phenomena"), Phenomenon[].class)),
                        Arrays.stream(state).map(UseState::valueOf).toList(),
                        r.getString("method_code"),
                        r.getString("tool"),
                        r.getString("ref_tag"),
                        PhotoRule.valueOf(r.getString("photo_rule")),
                        optional(r.getString("leak_kind"), LeakKind.class),
                        r.getObject("trend_rise_count", Integer.class),
                        r.getBigDecimal("trend_rate_pct"),
                        r.getInt("sort"),
                        r.getBoolean("enabled"));
        return new CheckItem(
                r.getObject("id", UUID.class),
                r.getInt("version"),
                r.getObject(standard ? "class_id" : "equipment_id", UUID.class),
                standard ? null : r.getObject("source_std_item_id", UUID.class),
                standard ? null : r.getObject("source_version", Integer.class),
                !standard && r.getBoolean("customized"),
                def);
    }

    UUID save(
            boolean standard,
            UUID parent,
            CheckItem old,
            CheckDefinition item,
            CheckItem source,
            UUID actor,
            OffsetDateTime now) {
        UUID id = old == null ? ids.newId() : old.id();
        var p =
                new MapSqlParameterSource("parent", parent)
                        .addValue("id", id)
                        .addValue("actor", actor)
                        .addValue("at", now)
                        .addValue("version", old == null ? null : old.version())
                        .addValue("source", source == null ? null : source.id())
                        .addValue("source_version", source == null ? null : source.version())
                        .addValue("customized", source == null)
                        .addValue("code", item.code())
                        .addValue("name", item.name())
                        .addValue("layer", Objects.toString(item.layer(), null))
                        .addValue("item_type", Objects.toString(item.itemType(), null))
                        .addValue("points", json.writeValueAsString(item.points()))
                        .addValue("unit_code", item.unitCode())
                        .addValue("warn_low", item.warnLow())
                        .addValue("warn_high", item.warnHigh())
                        .addValue("alarm_low", item.alarmLow())
                        .addValue("alarm_high", item.alarmHigh())
                        .addValue("count_level", Objects.toString(item.countLevel(), null))
                        .addValue("phenomena", json.writeValueAsString(item.phenomena()))
                        .addValue(
                                "applicable_states",
                                "{"
                                        + String.join(
                                                ",",
                                                item.applicableStates().stream()
                                                        .map(Enum::name)
                                                        .toList())
                                        + "}")
                        .addValue("method_code", item.methodCode())
                        .addValue("tool", item.tool())
                        .addValue("ref_tag", item.refTag())
                        .addValue("photo_rule", Objects.toString(item.photoRule(), null))
                        .addValue("leak_kind", Objects.toString(item.leakKind(), null))
                        .addValue("trend_rise_count", item.trendRiseCount())
                        .addValue("trend_rate_pct", item.trendRatePct())
                        .addValue("sort", item.sort())
                        .addValue("enabled", item.enabled());
        try {
            int count;
            if (standard && old == null)
                count =
                        write.update(
                                """
                                insert into inspection.class_std_item(id,created_at,created_by,class_id,
                                    code,name,layer,item_type,points,unit_code,warn_low,warn_high,alarm_low,alarm_high,count_level,phenomena,applicable_states,method_code,tool,ref_tag,photo_rule,leak_kind,trend_rise_count,trend_rate_pct,sort,enabled)
                                values(:id,:at,:actor,:parent,:code,:name,:layer,:item_type,cast(:points as jsonb),:unit_code,:warn_low,:warn_high,:alarm_low,:alarm_high,:count_level,cast(:phenomena as jsonb),cast(:applicable_states as varchar[]),:method_code,:tool,:ref_tag,:photo_rule,:leak_kind,:trend_rise_count,:trend_rate_pct,:sort,:enabled)
                                """,
                                p);
            else if (standard)
                count =
                        write.update(
                                """
                                update inspection.class_std_item set updated_at=:at,updated_by=:actor,version=version+1,
                                    (code,name,layer,item_type,points,unit_code,warn_low,warn_high,alarm_low,alarm_high,count_level,phenomena,applicable_states,method_code,tool,ref_tag,photo_rule,leak_kind,trend_rise_count,trend_rate_pct,sort,enabled)=(:code,:name,:layer,:item_type,cast(:points as jsonb),:unit_code,:warn_low,:warn_high,:alarm_low,:alarm_high,:count_level,cast(:phenomena as jsonb),cast(:applicable_states as varchar[]),:method_code,:tool,:ref_tag,:photo_rule,:leak_kind,:trend_rise_count,:trend_rate_pct,:sort,:enabled)
                                where id=:id and class_id=:parent and version=:version
                                """,
                                p);
            else if (old == null)
                count =
                        write.update(
                                """
                                insert into inspection.equip_check_item(id,created_at,created_by,equipment_id,source_std_item_id,source_version,customized,
                                    code,name,layer,item_type,points,unit_code,warn_low,warn_high,alarm_low,alarm_high,count_level,phenomena,applicable_states,method_code,tool,ref_tag,photo_rule,leak_kind,trend_rise_count,trend_rate_pct,sort,enabled)
                                values(:id,:at,:actor,:parent,:source,:source_version,:customized,:code,:name,:layer,:item_type,cast(:points as jsonb),:unit_code,:warn_low,:warn_high,:alarm_low,:alarm_high,:count_level,cast(:phenomena as jsonb),cast(:applicable_states as varchar[]),:method_code,:tool,:ref_tag,:photo_rule,:leak_kind,:trend_rise_count,:trend_rate_pct,:sort,:enabled)
                                """,
                                p);
            else
                count =
                        write.update(
                                """
                                update inspection.equip_check_item set updated_at=:at,updated_by=:actor,version=version+1,
                                    customized=:customized,source_version=coalesce(:source_version,source_version),
                                    (code,name,layer,item_type,points,unit_code,warn_low,warn_high,alarm_low,alarm_high,count_level,phenomena,applicable_states,method_code,tool,ref_tag,photo_rule,leak_kind,trend_rise_count,trend_rate_pct,sort,enabled)=(:code,:name,:layer,:item_type,cast(:points as jsonb),:unit_code,:warn_low,:warn_high,:alarm_low,:alarm_high,:count_level,cast(:phenomena as jsonb),cast(:applicable_states as varchar[]),:method_code,:tool,:ref_tag,:photo_rule,:leak_kind,:trend_rise_count,:trend_rate_pct,:sort,:enabled)
                                where id=:id and equipment_id=:parent and version=:version
                                    and (:customized or (not customized and source_std_item_id=:source and source_version<:source_version))
                                """,
                                p);
            written(count);
            return id;
        } catch (DuplicateKeyException e) {
            throw changed();
        }
    }
}
