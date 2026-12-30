package com.plant.eam.asset.app;

import com.plant.eam.attr.api.*;
import com.plant.eam.authz.api.*;
import com.plant.eam.common.*;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.*;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.*;

@Service
@NoDataScope(reason = "在线统计在聚合前按实物同一授权三维过滤，装置与分类单独过滤；定时日结仅写计数，不可作为在线授权依据")
public class AssetQuality {
    private static final int MAX_PAGE_SIZE = 200;

    public enum Metric {
        ALL,
        REQUIRED,
        TEMPLATE,
        REGISTRATION,
        ASSESSMENT,
        LABEL,
        UNVERIFIED,
        DIFFERENCE
    }

    public record QualityDevice(
            UUID id,
            String equipCode,
            String name,
            String tagNo,
            int missingFields,
            List<Metric> issues) {}

    public record QualityGroup(
            UUID unitId,
            String unitName,
            UUID classId,
            String className,
            int total,
            int missingFields,
            Map<String, Integer> counts) {}

    public record QualityReport(List<QualityGroup> groups, PageResult<QualityDevice> devices) {}

    private record Group(UUID unit, String unitName, UUID category, String className) {}

    private record Edition(UUID category, UUID version) {}

    private record Grants(UUID actor, String equipment, String units, String classes) {}

    private final JdbcTemplate db;
    private final AttrTemplateApi templates;
    private final EquipmentQualityApi original;
    private final ObjectMapper json;
    private final PermissionApi permissions;
    private final UserScopeApi scopes;
    private final DataScopeChecker access;

    public AssetQuality(
            JdbcTemplate db,
            AttrTemplateApi templates,
            EquipmentQualityApi original,
            ObjectMapper json,
            PermissionApi permissions,
            UserScopeApi scopes,
            DataScopeChecker access) {
        this.db = db;
        this.templates = templates;
        this.original = original;
        this.json = json;
        this.permissions = permissions;
        this.scopes = scopes;
        this.access = access;
    }

    private static BizException denied() {
        return new BizException(CommonErrors.ACCESS_DENIED);
    }

    private String grants(UUID actor, String type) {
        var filter = scopes.scopeOf(actor, type, false);
        if (filter == null || !actor.equals(filter.userId()) || !type.equals(filter.docType()))
            throw denied();
        return filter.scopeGrantsJson();
    }

    private Grants authorize() {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null
                || !auth.isAuthenticated()
                || !(auth.getPrincipal() instanceof UserPrincipal user)) throw denied();
        for (var key :
                List.of(
                        "asset:quality:view",
                        "asset:equipment:view",
                        "asset:location:view",
                        "asset:class:view"))
            if (!permissions.has(user.userId(), key)) throw denied();
        var actor = user.userId();
        return new Grants(
                actor,
                grants(actor, "EQUIPMENT"),
                grants(actor, "ASSET_LOCATION"),
                grants(actor, "ASSET_CLASS"));
    }

    private static boolean absent(JsonNode value) {
        return value == null
                || value.isMissingNode()
                || value.isNull()
                || value.isTextual() && value.asText().isBlank()
                || value.isContainer() && value.isEmpty();
    }

    static int missing(JsonNode fields, JsonNode data) {
        return missingFor(fields, fields, data);
    }

    private record AttributePath(String code, String side) {}

    private record Definition(JsonNode field, JsonNode sideName) {
        boolean compatible(Definition other) {
            if (other == null || !Objects.equals(sideName, other.sideName)) return false;
            for (var key :
                    List.of("name", "help", "type", "unit", "dictType", "options", "multiple"))
                if (!field.path(key).equals(other.field.path(key))) return false;
            return true;
        }
    }

    private static Map<AttributePath, Definition> paths(JsonNode fields) {
        var paths = new HashMap<AttributePath, Definition>();
        for (var field : fields) {
            String code = field.path("code").asText();
            var sides = field.path("paired").path("sides");
            if (sides.isArray()) {
                for (var side : sides)
                    paths.put(
                            new AttributePath(code, side.path("code").asText()),
                            new Definition(field, side.get("name")));
            } else paths.put(new AttributePath(code, null), new Definition(field, null));
        }
        return paths;
    }

    static int missingFor(JsonNode old, JsonNode current, JsonNode data) {
        return missingFor(paths(old), paths(current), data);
    }

    // 旧版和当前版按真实路径去重，异单位或异含义只提示待核，不回写或换算原值。
    private static int missingFor(
            Map<AttributePath, Definition> old,
            Map<AttributePath, Definition> current,
            JsonNode data) {
        var missing = new HashSet<AttributePath>();
        for (var version : List.of(old, current))
            for (var entry : version.entrySet()) {
                var path = entry.getKey();
                if (!entry.getValue().field().path("required").asBoolean(false)) continue;
                var field = data.path(path.code());
                if (!entry.getValue().compatible(old.get(path))
                        || absent(path.side() == null ? field : field.path(path.side())))
                    missing.add(path);
            }
        return missing.size();
    }

    private static final class Totals {
        int total, fields;
        final Map<String, Integer> counts = new TreeMap<>();

        void add(QualityDevice device) {
            total++;
            fields += device.missingFields();
            for (var issue : device.issues()) counts.merge(issue.name(), 1, Integer::sum);
        }

        QualityGroup view(Group g) {
            return new QualityGroup(
                    g.unit(),
                    g.unitName(),
                    g.category(),
                    g.className(),
                    total,
                    fields,
                    Map.copyOf(counts));
        }
    }

    @Transactional(readOnly = true)
    public QualityReport report(
            UUID unit, UUID category, boolean unassigned, Metric metric, int page, int size) {
        if (page < 1 || size < 1 || size > MAX_PAGE_SIZE || unit != null && unassigned)
            throw new BizException(CommonErrors.BAD_REQUEST);
        var auth = SecurityContextHolder.getContext().getAuthentication();
        var before = authorize();
        if (unit != null) access.requireRead("ASSET_LOCATION", unit);
        if (category != null) access.requireRead("ASSET_CLASS", category);
        var result = calculate(before, unit, category, unassigned, metric, page, size);
        if (unit != null) access.requireRead("ASSET_LOCATION", unit);
        if (category != null) access.requireRead("ASSET_CLASS", category);
        if (auth != SecurityContextHolder.getContext().getAuthentication()
                || !before.equals(authorize())) throw denied();
        return result;
    }

    @Transactional
    public void snapshot(OffsetDateTime at) {
        var day = at.atZoneSameInstant(ZoneId.of("Asia/Shanghai")).toLocalDate();
        var groups = calculate(null, null, null, false, Metric.ALL, 1, 1).groups();
        for (var g : groups)
            db.update(
                    """
            insert into asset.quality_daily(day,unit_id,class_id,captured_at,counts) values(?,?,?,?,?::jsonb)
            on conflict(day,unit_id,class_id) do nothing
            """,
                    day,
                    g.unitId(),
                    g.classId(),
                    at,
                    json.writeValueAsString(
                            Map.of(
                                    "devices",
                                    g.total(),
                                    "fields",
                                    g.missingFields(),
                                    "issues",
                                    g.counts())));
    }

    private QualityReport calculate(
            Grants grants,
            UUID unit,
            UUID category,
            boolean unassigned,
            Metric metric,
            int page,
            int size) {
        var versions = new HashMap<Edition, Optional<Map<AttributePath, Definition>>>();
        var active = new HashMap<UUID, Optional<Map<AttributePath, Definition>>>();
        var groups = new LinkedHashMap<Group, Totals>();
        var devices = new ArrayList<QualityDevice>();
        long[] matches = {0};
        boolean daily = grants == null;
        db.query(
                """
            select e.id,e.equip_code,e.name,case when e.location_id is not null then e.tag_no end tag_no,e.unit_id,l.name unit_name,e.class_id,c.name class_name,
              e.attrs::text,e.attr_version_id,
              num_nulls(nullif(btrim(e.name),''),e.class_id,e.domain_code,e.manufacturer_id,e.model_id,
                  e.use_status,e.tech_status,e.special_equipment)
                + case when e.special_equipment and e.se_kind_code is null then 1 else 0 end base_missing,
              e.special_equipment and not exists(select 1 from asset.special_equipment_reg s where s.equipment_id=e.id) reg,
              e.criticality='A' and not exists(select 1 from asset.criticality_assessment a where a.equipment_id=e.id) assess,
              e.criticality in ('A','B') and e.qr_printed_at is null label,
              (select v.result from asset.verify_record v where v.equipment_id=e.id
                and v.location_id is not distinct from e.location_id
                and v.installation_id is not distinct from h.id
                order by v.verified_at desc,v.id desc limit 1) verification
            from asset.equipment e join asset.equip_class c on c.id=e.class_id
            left join asset.location l on l.id=e.unit_id
            left join asset.install_hist h on h.equipment_id=e.id and h.location_id=e.location_id and h.removed_at is null
            where (?::uuid is null or e.unit_id=?) and (?::uuid is null or e.class_id=?)
              and (not ? or e.unit_id is null)
              and (? or (
                exists(select 1 from jsonb_to_recordset(?::jsonb) as g(all_organizations boolean,org_ids jsonb,
                  all_specialties boolean,specialty_codes jsonb,all_domains boolean,domain_codes jsonb)
                  where (g.all_organizations or jsonb_exists(g.org_ids,e.owner_org_id::text))
                  and (g.all_specialties or jsonb_exists(g.specialty_codes,e.specialty_code))
                  and (g.all_domains or jsonb_exists(g.domain_codes,e.domain_code)))
                and (e.unit_id is null or exists(select 1 from jsonb_to_recordset(?::jsonb)
                  as g(all_organizations boolean,org_ids jsonb)
                  where g.all_organizations or jsonb_exists(g.org_ids,l.effective_owner_org_id::text)))
                and exists(select 1 from jsonb_to_recordset(?::jsonb) as g(all_organizations boolean,
                  all_specialties boolean,specialty_codes jsonb,all_domains boolean,domain_codes jsonb)
                  where g.all_organizations and (g.all_specialties or jsonb_exists(g.specialty_codes,c.specialty_code))
                  and (g.all_domains or jsonb_exists(g.domain_codes,c.domain_code)))))
            order by l.name,c.name,e.equip_code,e.id
            """,
                (org.springframework.jdbc.core.RowCallbackHandler)
                        r -> {
                            var group =
                                    new Group(
                                            r.getObject("unit_id", UUID.class),
                                            r.getString("unit_name"),
                                            r.getObject("class_id", UUID.class),
                                            r.getString("class_name"));
                            var edition =
                                    new Edition(
                                            group.category(),
                                            r.getObject("attr_version_id", UUID.class));
                            var old =
                                    versions.computeIfAbsent(
                                            edition,
                                            k ->
                                                    original.originalFields(
                                                                    k.category(), k.version())
                                                            .map(AssetQuality::paths));
                            var current =
                                    active.computeIfAbsent(
                                            group.category(),
                                            k ->
                                                    templates
                                                            .templateFor(
                                                                    "EQUIP_CLASS", k.toString())
                                                            .map(
                                                                    v ->
                                                                            paths(
                                                                                    v.definition()
                                                                                            .path(
                                                                                                    "fields"))));
                            var issues = new ArrayList<Metric>();
                            int fields = r.getInt("base_missing");
                            if (old.isEmpty() || current.isEmpty()) issues.add(Metric.TEMPLATE);
                            fields +=
                                    missingFor(
                                            old.orElse(Map.of()),
                                            current.orElse(Map.of()),
                                            json.readTree(
                                                    Objects.toString(r.getString("attrs"), "{}")));
                            if (fields > 0) issues.add(Metric.REQUIRED);
                            if (r.getBoolean("reg")) issues.add(Metric.REGISTRATION);
                            if (r.getBoolean("assess")) issues.add(Metric.ASSESSMENT);
                            if (r.getBoolean("label")) issues.add(Metric.LABEL);
                            String verification = r.getString("verification");
                            if (verification == null) issues.add(Metric.UNVERIFIED);
                            else if (!verification.equals("MATCH")) issues.add(Metric.DIFFERENCE);
                            var item =
                                    new QualityDevice(
                                            r.getObject("id", UUID.class),
                                            r.getString("equip_code"),
                                            r.getString("name"),
                                            r.getString("tag_no"),
                                            fields,
                                            List.copyOf(issues));
                            groups.computeIfAbsent(group, k -> new Totals()).add(item);
                            if (metric == Metric.ALL || issues.contains(metric)) {
                                if (matches[0]++ >= (long) (page - 1) * size
                                        && devices.size() < size) devices.add(item);
                            }
                        },
                unit,
                unit,
                category,
                category,
                unassigned,
                daily,
                daily ? "[]" : grants.equipment(),
                daily ? "[]" : grants.units(),
                daily ? "[]" : grants.classes());
        return new QualityReport(
                groups.entrySet().stream().map(e -> e.getValue().view(e.getKey())).toList(),
                new PageResult<>(devices, matches[0], page, size));
    }
}
