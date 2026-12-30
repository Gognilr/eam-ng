package com.plant.eam.inspection.app;

import static com.plant.eam.common.imports.ImportValueType.BOOLEAN;
import static com.plant.eam.common.imports.ImportValueType.CODE;
import static com.plant.eam.common.imports.ImportValueType.DECIMAL;
import static com.plant.eam.common.imports.ImportValueType.INTEGER;
import static com.plant.eam.common.imports.ImportValueType.TEXT;
import static com.plant.eam.inspection.api.InspectionModel.*;
import static com.plant.eam.inspection.app.InspectionAccess.*;

import com.plant.eam.common.*;
import com.plant.eam.common.imports.*;
import com.plant.eam.common.security.*;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import org.springframework.stereotype.*;

/** 一行完整定义。重复组按原顺序解析，空单元格不隐式增补业务值。 */
final class InspectionImportSheet {
    private static final int ROUTE_STOP_FIELDS = 3;
    private static final int MEASURING_POINT_FIELDS = 2;

    private InspectionImportSheet() {}

    static final String ITEMS = "INSP_CLASS_ITEMS",
            POINTS = "INSP_CHECKPOINTS",
            ROUTES_SHEET = "INSP_ROUTES";

    private static ImportColumn col(
            String code, String name, ImportValueType type, boolean required, String description) {
        return new ImportColumn(code, name, type, required, null, null, description);
    }

    static List<ImportColumn> columns(String kind) {
        var columns = new ArrayList<ImportColumn>();
        columns.add(col("code", "编码", CODE, true, "修改时与原记录编码相同"));
        columns.add(col("name", "名称", TEXT, true, ""));
        columns.add(col("enabled", "启用", BOOLEAN, true, "TRUE 或 FALSE"));
        switch (kind) {
            case ITEMS ->
                    columns.addAll(
                            List.of(
                                    col("classId", "子类 ID", ImportValueType.UUID, true, "第三级设备分类"),
                                    col(
                                            "layer",
                                            "检查层次",
                                            CODE,
                                            true,
                                            "PATROL、SPOT、PRECISION、CARE、CARE_JOINT"),
                                    col(
                                            "itemType",
                                            "检查项类型",
                                            CODE,
                                            true,
                                            "OBSERVE、MEASURE、COUNT、TEXT、PHOTO"),
                                    col("points", "测点", TEXT, false, "依次填写 编码=名称，用英文逗号分隔"),
                                    new ImportColumn(
                                            "unitCode", "计量单位", CODE, false, null, "UNIT", "测量项必填"),
                                    col("warnLow", "预警下限", DECIMAL, false, ""),
                                    col("warnHigh", "预警上限", DECIMAL, false, ""),
                                    col("alarmLow", "报警下限", DECIMAL, false, ""),
                                    col("alarmHigh", "报警上限", DECIMAL, false, ""),
                                    col("countLevel", "计数异常级别", CODE, false, "WARN、ALARM、URGENT"),
                                    col("phenomena", "异常现象", TEXT, false, "现象编码或编码=级别，用英文逗号分隔"),
                                    col("states", "适用使用状态", TEXT, true, "使用状态编码用英文逗号分隔"),
                                    new ImportColumn(
                                            "methodCode",
                                            "检查方法",
                                            CODE,
                                            false,
                                            null,
                                            "INSP_METHOD",
                                            ""),
                                    col("tool", "工具", TEXT, false, ""),
                                    col("refTag", "参考仪表位号", TEXT, false, "仅作提示"),
                                    col(
                                            "photoRule",
                                            "拍照规则",
                                            CODE,
                                            true,
                                            "ALWAYS、ON_ABNORMAL、NEVER"),
                                    col("leakKind", "密封类型", CODE, false, "DYNAMIC、STATIC"),
                                    col("trendRiseCount", "连续上升次数", INTEGER, false, ""),
                                    col("trendRatePct", "变化率百分值", DECIMAL, false, ""),
                                    col("sort", "顺序", INTEGER, true, "")));
            case POINTS ->
                    columns.add(
                            col(
                                    "locationId",
                                    "位置 ID",
                                    ImportValueType.UUID,
                                    true,
                                    "依位置获得属地，标签仅在终端绑定"));
            case ROUTES_SHEET ->
                    columns.addAll(
                            List.of(
                                    col(
                                            "layer",
                                            "检查层次",
                                            CODE,
                                            true,
                                            "PATROL、SPOT、PRECISION、CARE、CARE_JOINT"),
                                    col("ownerOrgId", "属地 ID", ImportValueType.UUID, true, ""),
                                    // hardcode-ok: 既有导入模板 teamOrgId 列标题，实际标识由每行传入。
                                    col("teamOrgId", "班组 ID", ImportValueType.UUID, true, ""),
                                    col("interval", "路线最短间隔秒", INTEGER, false, ""),
                                    col(
                                            "stops",
                                            "有序点位及实物",
                                            TEXT,
                                            true,
                                            "每行填 打卡点ID|与上点最短间隔秒|设备ID,设备ID。沿用路线间隔时中间留空")));
            default -> throw bad();
        }
        columns.add(col("id", "原记录 ID", ImportValueType.UUID, false, "维护时必填，新增留空"));
        columns.add(col("version", "原版本", INTEGER, false, "维护时必填，新增留空"));
        columns.add(col("template_" + kind + "_v1", "模板标记", TEXT, false, "本列保留，勿填写"));
        return List.copyOf(columns);
    }

    static String text(ImportRow r, String key) {
        Object value = r.values().get(key);
        if (value == null || value.toString().isBlank()) return null;
        return value.toString().strip();
    }

    static Integer integer(ImportRow r, String key) {
        String v = text(r, key);
        return v == null ? null : Integer.valueOf(v);
    }

    private static BigDecimal decimal(ImportRow r, String key) {
        String v = text(r, key);
        return v == null ? null : new BigDecimal(v);
    }

    private static <T extends Enum<T>> T choice(ImportRow r, String key, Class<T> type) {
        String s = text(r, key);
        return s == null ? null : Enum.valueOf(type, s);
    }

    static java.util.UUID uuid(String s) {
        if (s == null) return null;
        var value = java.util.UUID.fromString(s);
        if (!value.toString().equalsIgnoreCase(s)) throw bad();
        return value;
    }

    private static List<String> list(String value) {
        if (value == null) return List.of();
        return Arrays.stream(value.split(",", -1)).map(String::strip).toList();
    }

    private static RouteStop stop(String line) {
        var parts = line.split("[|]", -1);
        if (parts.length != ROUTE_STOP_FIELDS) throw bad();
        return new RouteStop(
                uuid(parts[0].strip()),
                parts[1].isBlank() ? null : Integer.valueOf(parts[1].strip()),
                list(parts[2]).stream().map(InspectionImportSheet::uuid).toList());
    }

    static Object body(String kind, ImportRow r) {
        var version = integer(r, "version");
        String code = text(r, "code"), name = text(r, "name"), flag = text(r, "enabled");
        if (!"true".equalsIgnoreCase(flag) && !"false".equalsIgnoreCase(flag)) throw bad();
        boolean enabled = Boolean.parseBoolean(flag);
        if (POINTS.equals(kind))
            return new CheckpointWrite(version, code, name, uuid(text(r, "locationId")), enabled);
        var layer = choice(r, "layer", Layer.class);
        if (ROUTES_SHEET.equals(kind)) {
            var stops = text(r, "stops");
            if (stops == null) throw bad();
            return new RouteWrite(
                    version,
                    code,
                    name,
                    layer,
                    uuid(text(r, "ownerOrgId")),
                    uuid(text(r, "teamOrgId")),
                    integer(r, "interval"),
                    enabled,
                    stops.lines().map(InspectionImportSheet::stop).toList());
        }
        var points =
                list(text(r, "points")).stream()
                        .map(
                                s -> {
                                    var pair = s.split("=", 2);
                                    if (pair.length != MEASURING_POINT_FIELDS) throw bad();
                                    return new MeasuringPoint(pair[0].strip(), pair[1].strip());
                                })
                        .toList();
        var phenomena =
                list(text(r, "phenomena")).stream()
                        .map(
                                s -> {
                                    var pair = s.split("=", 2);
                                    return new Phenomenon(
                                            pair[0].strip(),
                                            pair.length == 1
                                                    ? null
                                                    : Severity.valueOf(pair[1].strip()));
                                })
                        .toList();
        return new CheckWrite(
                version,
                new CheckDefinition(
                        code,
                        name,
                        layer,
                        choice(r, "itemType", CheckType.class),
                        points,
                        text(r, "unitCode"),
                        decimal(r, "warnLow"),
                        decimal(r, "warnHigh"),
                        decimal(r, "alarmLow"),
                        decimal(r, "alarmHigh"),
                        choice(r, "countLevel", Severity.class),
                        phenomena,
                        list(text(r, "states")).stream().map(UseState::valueOf).toList(),
                        text(r, "methodCode"),
                        text(r, "tool"),
                        text(r, "refTag"),
                        choice(r, "photoRule", PhotoRule.class),
                        choice(r, "leakKind", LeakKind.class),
                        integer(r, "trendRiseCount"),
                        decimal(r, "trendRatePct"),
                        integer(r, "sort"),
                        enabled));
    }
}
