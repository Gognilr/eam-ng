package com.plant.eam.maint.app;

import static com.plant.eam.maint.app.WorkOrderService.*;

import com.plant.eam.asset.api.*;
import com.plant.eam.audit.api.*;
import com.plant.eam.authz.api.*;
import com.plant.eam.common.security.*;
import com.plant.eam.config.api.*;
import com.plant.eam.maint.app.RepairDesk.DeskOption;
import jakarta.validation.constraints.*;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** B04 §5.8。仅从受理的动作原件计次，选项列表和自由文字均不增加频率。 */
@Component
@NoDataScope(reason = "配置读写走分类接口及 ASSET_CLASS 实时范围，报修和完工只接已核验工单实物")
public class FailureChoices {
    private static final int LEAF_CLASS_LEVEL = 3;
    private static final int LABEL_LENGTH = 120;

    public record FailureChoice(
            String kind,
            String code,
            String name,
            String source,
            String parent,
            int sort,
            int uses) {}

    public record FailurePicks(
            @Size(max = 40) String part,
            @Size(max = 40) String mode,
            @Size(max = 40) String cause,
            @Size(max = 40) String measure) {}

    public record FailureSetting(
            UUID id,
            String code,
            String name,
            int sort,
            boolean enabled,
            boolean valid,
            int version,
            int uses) {}

    public record FailureChange(
            @NotNull UUID classId,
            @NotBlank @Size(max = 40) String code,
            @NotNull Integer sort,
            @NotNull Boolean enabled,
            @PositiveOrZero Integer version) {}

    public record FailureSetup(
            List<FailureSetting> settings, List<DeskOption> remaining, List<FailureChoice> parts) {}

    private final JdbcTemplate db;
    private final DictionaryApi dictionary;
    private final EquipmentApi equipment;
    private final ClassificationApi classes;
    private final ClassPartApi parts;
    private final EquipmentBomApi bom;
    private final PermissionApi rights;
    private final DataScopeChecker access;
    private final AuditApi audit;
    private final Clock clock;

    FailureChoices(
            JdbcTemplate db,
            DictionaryApi dictionary,
            EquipmentApi equipment,
            ClassificationApi classes,
            ClassPartApi parts,
            EquipmentBomApi bom,
            PermissionApi rights,
            DataScopeChecker access,
            AuditApi audit,
            Clock clock) {
        this.db = db;
        this.dictionary = dictionary;
        this.equipment = equipment;
        this.classes = classes;
        this.parts = parts;
        this.bom = bom;
        this.rights = rights;
        this.access = access;
        this.audit = audit;
        this.clock = clock;
    }

    private static boolean applies(DictionaryItemView item, String specialty) {
        var required = item.extra().get("specialty");
        return item.enabled() && (required == null || required.equals(specialty));
    }

    private List<DictionaryItemView> items(String type, String specialty) {
        return dictionary.all().stream()
                .filter(t -> type.equals(t.code()))
                .flatMap(t -> t.items().stream())
                .filter(i -> applies(i, specialty))
                .toList();
    }

    private List<FailureSetting> settings(UUID type, String specialty) {
        var names = new HashMap<String, String>();
        items("WO_PHENOMENON", specialty).forEach(i -> names.put(i.code(), i.name()));
        return db.query(
                """
                select c.*,coalesce(p.use_count,0) as uses from maint.class_phenomenon c
                left join maint.pick_stat p on p.kind='PHENOMENON' and p.class_id=c.class_id and p.code=c.phenomenon_code
                where c.class_id=? order by uses desc,c.sort,c.phenomenon_code
                """,
                (r, n) -> {
                    var code = r.getString("phenomenon_code");
                    return new FailureSetting(
                            r.getObject("id", UUID.class),
                            code,
                            names.getOrDefault(code, code),
                            r.getInt("sort"),
                            r.getBoolean("enabled"),
                            names.containsKey(code),
                            r.getInt("version"),
                            r.getInt("uses"));
                },
                type);
    }

    List<DeskOption> phenomena(EquipmentRef asset) {
        return settings(asset.classId(), asset.specialtyCode()).stream()
                .filter(s -> s.enabled() && s.valid())
                .map(s -> new DeskOption(s.code(), s.name()))
                .toList();
    }

    private ClassificationRef leaf(UUID id) {
        var type = classes.get(id);
        if (type.level() != LEAF_CLASS_LEVEL || !type.enabled()) throw absent();
        return type;
    }

    List<DeskOption> phenomena(UUID id) {
        return settings(id, leaf(id).specialtyCode()).stream()
                .filter(s -> s.enabled() && s.valid())
                .map(s -> new DeskOption(s.code(), s.name()))
                .toList();
    }

    private ClassificationRef config(UserPrincipal user, UUID id) {
        if (user.deviceId() != null || !rights.has(user.userId(), "maint:config:edit"))
            throw denied();
        var type = leaf(id);
        access.requireWrite("ASSET_CLASS", id);
        return type;
    }

    FailureSetup setup(UserPrincipal user, UUID id) {
        var type = config(user, id);
        var settings = settings(id, type.specialtyCode());
        var remaining =
                items("WO_PHENOMENON", type.specialtyCode()).stream()
                        .filter(i -> settings.stream().noneMatch(s -> i.code().equals(s.code())))
                        .map(i -> new DeskOption(i.code(), i.name()))
                        .toList();
        var options = classParts(id, counts(id));
        if (!type.equals(config(user, id))) throw stale();
        return new FailureSetup(settings, remaining, options);
    }

    FailureSetup change(UserPrincipal user, UUID id, FailureChange input) {
        var type = config(user, input.classId());
        if (input.enabled()
                && !applies(
                        dictionary.requireEnabledForReference("WO_PHENOMENON", input.code()),
                        type.specialtyCode())) throw bad();
        var now = OffsetDateTime.now(clock);
        if (id == null) {
            if (input.version() != null || !input.enabled()) throw bad();
            if (db.update(
                            """
                    insert into maint.class_phenomenon(created_at,created_by,updated_at,updated_by,class_id,phenomenon_code,sort)
                    values(?,?,?,?,?,?,?) on conflict do nothing
                    """,
                            now,
                            user.userId(),
                            now,
                            user.userId(),
                            type.id(),
                            input.code(),
                            input.sort())
                    != 1) throw stale();
        } else {
            if (input.version() == null) throw bad();
            if (db.update(
                            """
                    update maint.class_phenomenon set enabled=?,sort=?,version=version+1,updated_at=?,updated_by=?
                    where id=? and class_id=? and phenomenon_code=? and version=?
                    """,
                            input.enabled(),
                            input.sort(),
                            now,
                            user.userId(),
                            id,
                            type.id(),
                            input.code(),
                            input.version())
                    != 1) throw stale();
        }
        audit.log(
                new AuditCommand(
                        "BUSINESS",
                        "maint.phenomenon.save",
                        "maint",
                        "ASSET_CLASS",
                        type.id(),
                        user.userId(),
                        user.getUsername(),
                        "维护子类常见现象",
                        input));
        return setup(user, type.id());
    }

    private Map<String, Integer> counts(UUID type) {
        var map = new HashMap<String, Integer>();
        db.query(
                "select kind,code,use_count from maint.pick_stat where class_id=?",
                r -> {
                    map.put(r.getString(1) + "/" + r.getString(2), r.getInt(3));
                },
                type);
        return map;
    }

    private List<FailureChoice> classParts(UUID type, Map<String, Integer> counts) {
        return parts.list(type).stream()
                .filter(ClassPartRef::enabled)
                .map(
                        v ->
                                new FailureChoice(
                                        "PART",
                                        "C:" + v.id(),
                                        v.name(),
                                        "CLASS",
                                        v.code(),
                                        v.sort(),
                                        counts.getOrDefault("PART/C:" + v.id(), 0)))
                .toList();
    }

    List<FailureChoice> choices(UserPrincipal u, EquipmentRef e) {
        var result = new ArrayList<FailureChoice>();
        var freq = counts(e.classId());
        if (rights.has(u.userId(), "asset:class:view")
                && access.canRead("ASSET_CLASS", e.classId()))
            result.addAll(classParts(e.classId(), freq));
        if (rights.has(u.userId(), "asset:bom:edit")) {
            for (int page = 1; ; page++) {
                var batch = bom.equipment(e.id(), page, 100);
                for (var part : batch.items()) {
                    if (e.id().equals(part.equipmentId()) && !blank(part.partName()))
                        result.add(
                                new FailureChoice(
                                        "PART",
                                        "B:" + part.id(),
                                        part.partName(),
                                        "BOM",
                                        part.partCode(),
                                        part.sort(),
                                        freq.getOrDefault("PART/B:" + part.id(), 0)));
                }
                if (batch.items().isEmpty() || (long) page * batch.size() >= batch.total()) break;
            }
        }
        for (String kind : List.of("MODE", "CAUSE", "MEASURE")) {
            var values = items("FAULT_" + kind, e.specialtyCode());
            for (var v : values) {
                String parent = null;
                if (v.parentCode() != null) {
                    parent =
                            values.stream()
                                    .filter(p -> p.code().equals(v.parentCode()))
                                    .map(DictionaryItemView::name)
                                    .findFirst()
                                    .orElse(null);
                    if (parent == null) continue;
                }
                result.add(
                        new FailureChoice(
                                kind,
                                v.code(),
                                v.name(),
                                "DICT",
                                parent,
                                v.sort(),
                                freq.getOrDefault(kind + "/" + v.code(), 0)));
            }
        }
        return result.stream()
                .filter(c -> c.name().length() <= LABEL_LENGTH)
                .sorted(
                        Comparator.comparingInt(FailureChoice::uses)
                                .reversed()
                                .thenComparingInt(FailureChoice::sort)
                                .thenComparing(FailureChoice::code))
                .toList();
    }

    DictionaryItemView requirePhenomenon(EquipmentRef e, String code) {
        var item = dictionary.requireEnabledForReference("WO_PHENOMENON", code);
        if (!applies(item, e.specialtyCode())
                || db.queryForList(
                                        """
                select id from maint.class_phenomenon where class_id=? and phenomenon_code=? and enabled for share
                """,
                                        UUID.class,
                                        e.classId(),
                                        code)
                                .size()
                        != 1) throw bad();
        return item;
    }

    void report(WorkView w, String code, String label) {
        var e = equipment.get(w.equipmentId());
        var item = requirePhenomenon(e, code);
        if (!item.name().equals(label)) throw stale();
        count(w.id(), w.version(), e.classId(), "PHENOMENON", code, label);
    }

    void complete(UserPrincipal u, State r, RepairRecord record) {
        if (record.picks() == null) return;
        var e = equipment.get(r.device());
        var options = choices(u, e);
        var p = record.picks();
        select(r, e, options, "PART", p.part(), record.part());
        select(r, e, options, "MODE", p.mode(), record.mode());
        select(r, e, options, "CAUSE", p.cause(), record.cause());
        select(r, e, options, "MEASURE", p.measure(), record.measure());
        if (p.measure() != null
                && Boolean.TRUE.equals(
                        dictionary
                                .requireEnabledForReference("FAULT_MEASURE", p.measure())
                                .extra()
                                .get("followUp"))
                && !"TEMPORARY".equals(record.repairResult())) throw missing("临时措施须使用临时处理并跟踪");
    }

    private void select(
            State r,
            EquipmentRef e,
            List<FailureChoice> choices,
            String kind,
            String code,
            String name) {
        if (code == null) return;
        if (choices.stream()
                .noneMatch(
                        v ->
                                kind.equals(v.kind())
                                        && code.equals(v.code())
                                        && name.equals(v.name()))) throw stale();
        if (!"PART".equals(kind)) {
            var item = dictionary.requireEnabledForReference("FAULT_" + kind, code);
            if (!applies(item, e.specialtyCode()) || !item.name().equals(name)) throw stale();
        }
        count(r.id(), r.version() + 1, e.classId(), kind, code, name);
    }

    private void count(UUID order, int version, UUID type, String kind, String code, String label) {
        var now = OffsetDateTime.now(clock);
        if (db.update(
                        """
                insert into maint.wo_pick(wo_id,version,kind,class_id,code,name,chosen_at)
                values(?,?,?,?,?,?,?) on conflict do nothing
                """,
                        order,
                        version,
                        kind,
                        type,
                        code,
                        label,
                        now)
                == 0) return;
        db.update(
                """
                insert into maint.pick_stat(kind,class_id,code,use_count,last_used_at) values(?,?,?,1,?)
                on conflict(kind,class_id,code) do update set use_count=pick_stat.use_count+1,
                    last_used_at=greatest(pick_stat.last_used_at,excluded.last_used_at)
                """,
                kind,
                type,
                code,
                now);
    }
}
