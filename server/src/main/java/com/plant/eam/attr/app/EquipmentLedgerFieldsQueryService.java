package com.plant.eam.attr.app;

import com.plant.eam.attr.api.*;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.NoDataScope;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** P3 §2.4、Q-688。以发布索引核对定义，逐项确定同一子类内的原版本适用范围。 */
@Service
@NoDataScope(reason = "仅查 attr 自有的子类及通用发布定义，调用方已核设备和分类权限，禁止按客户端指定的历史版本查模板")
public class EquipmentLedgerFieldsQueryService implements EquipmentLedgerFieldsApi {
    private static final Set<String> SCALARS =
            Set.of(
                    "NUMBER",
                    "INTEGER",
                    "TEXT",
                    "TEXTAREA",
                    "BOOLEAN",
                    "DATE",
                    "DATETIME",
                    "ENUM",
                    "DICT");
    private final JdbcTemplate jdbc;
    private final AttrTemplateApi templates;
    private final AttrDefinitionProcessor processor;
    private final ObjectMapper json;

    public EquipmentLedgerFieldsQueryService(
            JdbcTemplate jdbc,
            AttrTemplateApi templates,
            AttrDefinitionProcessor processor,
            ObjectMapper json) {
        this.jdbc = jdbc;
        this.templates = templates;
        this.processor = processor;
        this.json = json;
    }

    @Override
    @Transactional(readOnly = true, propagation = Propagation.MANDATORY)
    public Catalog forClass(UUID classId) {
        if (AttrActor.current().id() == null || classId == null)
            throw new BizException(CommonErrors.ACCESS_DENIED);
        var selected = templates.templateFor("EQUIP_CLASS", classId.toString());
        if (selected.isEmpty()) return new Catalog(null, List.of());
        UUID current = selected.get().versionId();
        Map<UUID, Map<String, Definition>> versions = new LinkedHashMap<>();
        // 按版本批量读取，发布索引和字段定义来自同一快照。已退役版本不要求仍是当前版本。
        jdbc.query(
                """
            select v.id,v.definition::text,
                   coalesce(jsonb_agg(to_jsonb(i) order by i.field_path) filter (where i.field_path is not null),'[]')::text as entries
            from sys.attr_template t join sys.attr_template_version v on t.id=v.template_id
            left join sys.attr_field_index i on i.template_version_id=v.id and i.scope='FIELD'
            where t.target_kind='EQUIP_CLASS' and (t.target_ref=? or t.target_ref is null)
              and (v.status='RETIRED' or (v.status='PUBLISHED' and t.current_version_id=v.id))
            group by v.id order by v.id
            """,
                rs -> {
                    versions.put(
                            rs.getObject("id", UUID.class),
                            read(
                                    json.readTree(rs.getString("definition")),
                                    json.readTree(rs.getString("entries"))));
                },
                classId.toString());
        if (!versions.containsKey(current)) throw new BizException(CommonErrors.NOT_FOUND);
        var fields = new ArrayList<Field>();
        for (var now : versions.get(current).values()) {
            var searches = new HashSet<UUID>();
            var columns = new HashSet<UUID>();
            versions.forEach(
                    (version, definitions) -> {
                        var original = definitions.get(now.index().fieldPath());
                        if (original == null || !now.meaning().equals(original.meaning())) return;
                        if (now.index().searchable() && original.index().searchable())
                            searches.add(version);
                        if (now.index().listable() && original.index().listable())
                            columns.add(version);
                    });
            fields.add(new Field(now.index(), now.meaning().options(), searches, columns));
        }
        return new Catalog(current, fields);
    }

    private record Meaning(
            String name,
            String side,
            String help,
            String type,
            String unit,
            String dictionary,
            Map<String, String> options) {}

    private record Definition(FieldIndexEntry index, Meaning meaning) {}

    private Map<String, Definition> read(JsonNode definition, JsonNode rows) {
        var published = new HashSet<FieldIndexEntry>();
        for (var row : rows)
            published.add(
                    new FieldIndexEntry(
                            row.path("field_path").asString(),
                            row.path("label").asString(),
                            row.path("data_type").asString(),
                            text(row, "unit_code"),
                            text(row, "dict_type"),
                            "FIELD",
                            row.path("searchable").asBoolean(),
                            row.path("listable").asBoolean(),
                            row.path("importable").asBoolean()));
        Map<String, JsonNode> sources = new HashMap<>();
        for (var field : definition.path("fields")) {
            String key = text(field, "code");
            if (key == null || sources.put(key, field) != null) return Map.of();
        }
        Map<String, Definition> result = new LinkedHashMap<>();
        for (var entry : processor.fieldIndex(definition)) {
            if (!published.contains(entry)
                    || (!entry.searchable() && !entry.listable())
                    || !SCALARS.contains(entry.dataType())) continue;
            var path = entry.fieldPath().split("\\.", -1);
            var field = sources.get(path[0]);
            if (field == null
                    || (field.has("multiple")
                            && (!field.get("multiple").isBoolean()
                                    || field.get("multiple").asBoolean()))) continue;
            if (text(field, "name") == null || text(field, "name").isBlank()) continue;
            if ("DICT".equals(entry.dataType())
                    && (entry.dictType() == null || entry.dictType().isBlank())) continue;
            String side = null;
            if (field.has("paired")) {
                if (!"NUMBER".equals(entry.dataType()) && !"INTEGER".equals(entry.dataType()))
                    continue;
                // hardcode-ok: P3 §2.4 成对路径固定为字段编码、侧编码两段。
                if (path.length != 2) continue;
                for (var item : field.path("paired").path("sides"))
                    if (path[1].equals(text(item, "code"))) side = text(item, "name");
                if (side == null) continue;
            } else if (path.length != 1) continue;
            var options = new LinkedHashMap<String, String>();
            if ("ENUM".equals(entry.dataType())) {
                for (var option : field.path("options")) {
                    String key = text(option, "code"), label = text(option, "name");
                    if (key == null || label == null || options.put(key, label) != null)
                        return Map.of();
                }
                if (options.isEmpty()) continue;
            }
            var meaning =
                    new Meaning(
                            text(field, "name"),
                            side,
                            text(field, "help"),
                            entry.dataType(),
                            entry.unitCode(),
                            entry.dictType(),
                            options);
            if (result.put(entry.fieldPath(), new Definition(entry, meaning)) != null)
                return Map.of();
        }
        return result;
    }

    private static String text(JsonNode node, String key) {
        return node.path(key).isString() ? node.get(key).asString() : null;
    }
}
