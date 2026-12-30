package com.plant.eam.report.app;

import com.plant.eam.approval.api.*;
import com.plant.eam.audit.api.*;
import com.plant.eam.authz.api.*;
import com.plant.eam.common.*;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.*;
import com.plant.eam.config.api.*;
import com.plant.eam.iam.api.*;
import com.plant.eam.notify.api.*;
import com.plant.eam.org.api.*;
import com.plant.eam.report.api.TrialApi.*;
import com.plant.eam.report.domain.*;
import com.plant.eam.report.domain.ReportBook.Sheet;
import com.plant.eam.rule.api.*;
import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import tools.jackson.databind.*;

@Service
@Transactional
@NoDataScope(reason = "按当前任职和动作权限逐件核对原件范围，系统回执仅按绑定来源和持久化版本办理")
public class ReportDesk {
    private static final int SPECIALTY_LENGTH = 80;

    private final JdbcTemplate db;
    private final ReportingSources sources;
    private final TrialService trial;
    private final PermissionApi rights;
    private final RoleMembershipApi roles;
    private final Clock clock;
    private final AuditApi audit;
    private final ParamApi params;
    private final ObjectMapper json;

    public ReportDesk(
            JdbcTemplate db,
            TrialService trial,
            PermissionApi rights,
            RoleMembershipApi roles,
            Clock clock,
            AuditApi audit,
            ParamApi params,
            ObjectMapper json,
            ReportingSources sources) {
        this.sources = sources;
        this.db = db;
        this.trial = trial;
        this.rights = rights;
        this.roles = roles;
        this.clock = clock;
        this.audit = audit;
        this.params = params;
        this.json = json;
    }

    @io.swagger.v3.oas.annotations.media.Schema(name = "ReportRange")
    public record Range(
            @NotNull LocalDate month,
            UUID owner,
            UUID unit,
            String specialty,
            String domain,
            UUID equipment) {
        @com.fasterxml.jackson.annotation.JsonAnySetter
        public void unsupported(String field, Object value) {
            throw new IllegalArgumentException("请求包含未经登记的字段");
        }
    }

    @io.swagger.v3.oas.annotations.media.Schema(name = "ReportTargetEdit")
    public record TargetEdit(
            @NotBlank String code,
            int year,
            String direction,
            @PositiveOrZero BigDecimal value,
            int version,
            @jakarta.validation.Valid Range scope,
            UUID executor) {}

    @io.swagger.v3.oas.annotations.media.Schema(name = "ReportDefinition")
    public record Definition(
            @NotBlank String code,
            @NotBlank @Size(max = 100) String label,
            @Size(max = 500) String note,
            int position,
            boolean enabled,
            @Min(0) int version) {}

    @io.swagger.v3.oas.annotations.media.Schema(name = "ReportTarget")
    public record Target(int year, String direction, BigDecimal value, int version) {
        static Target from(ReviewPolicy.Target target) {
            return target == null
                    ? null
                    : new Target(
                            target.year(), target.direction(), target.value(), target.version());
        }
    }

    @io.swagger.v3.oas.annotations.media.Schema(name = "ReportIndicator")
    public record Indicator(Metric metric, Target target, Boolean missed, boolean verified) {}

    @io.swagger.v3.oas.annotations.media.Schema(name = "ReportEdition")
    public record Edition(
            String edition,
            Range range,
            OffsetDateTime cutoff,
            List<Indicator> indicators,
            Map<String, Fact> sources,
            List<ManualEntry> manual,
            List<String> exclusions) {}

    @io.swagger.v3.oas.annotations.media.Schema(name = "ReportLanding")
    public record Landing(
            List<Sheet> sheets,
            List<String> availableActions,
            Map<String, BigDecimal> suggestions,
            int deadline,
            List<Definition> definitions) {}

    @io.swagger.v3.oas.annotations.media.Schema(name = "ReportPanel")
    public record Panel(
            String mode, UUID project, int refreshSeconds, Edition report, List<String> notices) {}

    @io.swagger.v3.oas.annotations.media.Schema(name = "ReportQueryRequest")
    public record QueryRequest(
            @jakarta.validation.Valid @NotNull Range range, @NotNull Pivot query) {
        @com.fasterxml.jackson.annotation.JsonAnySetter
        public void unsupported(String field, Object value) {
            throw new IllegalArgumentException("请求包含未经登记的字段");
        }
    }

    @io.swagger.v3.oas.annotations.media.Schema(name = "ReportQueryResult")
    public record QueryResult(
            List<Pivot.Bucket> groups, Set<String> attributes, Map<String, Fact> sources) {}

    @io.swagger.v3.oas.annotations.media.Schema(name = "ReportPersonalQuery")
    public record PersonalQuery(
            UUID id, String name, QueryRequest request, UUID role, boolean own) {}

    @io.swagger.v3.oas.annotations.media.Schema(name = "ReportStoreQuery")
    public record StoreQuery(
            @NotBlank @Size(max = 100) String name,
            @NotNull @jakarta.validation.Valid QueryRequest request,
            UUID role) {}

    static BizException missing() {
        return new BizException(CommonErrors.NOT_FOUND);
    }

    static BizException conflict() {
        return new BizException(CommonErrors.VERSION_CONFLICT);
    }

    static void require(boolean value) {
        if (!value) throw new BizException(CommonErrors.BAD_REQUEST);
    }

    static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    LocalDate today() {
        return LocalDate.now(clock.withZone(ZONE));
    }

    void log(String action, UUID who, UUID subject) {
        if (audit.log(
                        new AuditCommand(
                                "BUSINESS",
                                "report." + action,
                                "report",
                                null,
                                subject,
                                who,
                                null,
                                "报表办理",
                                Map.of()))
                == null) throw conflict();
    }

    public Landing landing() {
        UUID who = trial.actor("kpi:view");
        List<String> actions =
                List.of(
                                "monthly:edit",
                                "monthly:view",
                                "target:edit",
                                "config:edit",
                                "manual:fill",
                                "query:use",
                                "dashboard:view")
                        .stream()
                        .filter(k -> rights.has(who, "report:" + k))
                        .toList();
        var defaults =
                json.readValue(
                        params.requiredValue("report.targets"),
                        new tools.jackson.core.type.TypeReference<Map<String, BigDecimal>>() {});
        return new Landing(
                ReportBook.SHEETS.stream()
                        .filter(s -> rights.has(who, "report:rpt:" + s.code()))
                        .toList(),
                actions,
                defaults,
                params.requiredInteger("report.manual-fill.deadline-day"),
                actions.contains("config:edit") ? List.copyOf(definitions().values()) : List.of());
    }

    private Map<String, Definition> definitions() {
        var values = new TreeMap<String, Definition>();
        db.query(
                "select distinct on(code) * from report.kpi_definition order by code,version desc",
                (org.springframework.jdbc.core.RowCallbackHandler)
                        r ->
                                values.put(
                                        r.getString("code"),
                                        new Definition(
                                                r.getString("code"),
                                                r.getString("label"),
                                                r.getString("note"),
                                                r.getInt("sort_order"),
                                                r.getBoolean("enabled"),
                                                r.getInt("version"))));
        return values;
    }

    public Definition configure(Definition edit) {
        var who = trial.actor("config:edit");
        require(ReportBook.SHEETS.stream().anyMatch(s -> s.indicators().contains(edit.code())));
        db.queryForList(
                "select pg_advisory_xact_lock(hashtextextended(?,0))", "definition/" + edit.code());
        var prior = definitions().get(edit.code());
        if ((prior == null ? 0 : prior.version()) != edit.version()) throw conflict();
        var id =
                db.queryForObject(
                        """
            insert into report.kpi_definition(code,label,note,sort_order,enabled,version,created_by)
            values(?,?,?,?,?,?,?) returning id
            """,
                        UUID.class,
                        edit.code(),
                        edit.label(),
                        Objects.toString(edit.note(), ""),
                        edit.position(),
                        edit.enabled(),
                        edit.version() + 1,
                        who);
        log("definition", who, id);
        return definitions().get(edit.code());
    }

    Map<String, ReviewPolicy.Target> targets(int year) {
        return targets(year, "");
    }

    Map<String, ReviewPolicy.Target> targets(int year, String dimension) {
        var result = new TreeMap<String, ReviewPolicy.Target>();
        db.query(
                "select distinct on(code) * from report.kpi_target where year=? and dimension=? order by code,version desc",
                (org.springframework.jdbc.core.RowCallbackHandler)
                        r ->
                                result.put(
                                        r.getString("code"),
                                        new ReviewPolicy.Target(
                                                year,
                                                r.getString("direction"),
                                                r.getBigDecimal("target"),
                                                r.getInt("version"))),
                year,
                dimension);
        return result;
    }

    public Target target(TargetEdit input) {
        var who = trial.actor("target:edit");
        require(
                input.direction() != null
                        && Set.of("HIGHER", "LOWER").contains(input.direction())
                        && (input.value() == null || input.value().signum() >= 0)
                        && input.year() > 0
                        && input.version() >= 0
                        && ReportBook.SHEETS.stream()
                                .anyMatch(s -> s.indicators().contains(input.code())));
        var r = input.scope();
        require(input.executor() == null || r != null);
        if (r != null && r.specialty() != null)
            require(!r.specialty().isBlank() && r.specialty().length() <= SPECIALTY_LENGTH);
        String dimension =
                r == null ? "" : ReviewPolicy.dimension(r.unit(), r.specialty(), input.executor());
        if (!dimension.isEmpty()) {
            require(input.year() == r.month().getYear());
            var rows =
                    trial.calculateFor(
                                    who,
                                    r.month(),
                                    r.owner(),
                                    r.unit(),
                                    r.specialty(),
                                    r.domain(),
                                    r.equipment(),
                                    true)
                            .sources();
            if (rows.values().stream()
                    .noneMatch(
                            f ->
                                    input.executor() == null
                                            || "CLOSED".equals(f.kind())
                                                    && input.executor()
                                                            .toString()
                                                            .equals(f.state()))) throw missing();
            if (input.executor() != null) {
                trial.actor("rpt:exec-unit-perf");
                require(input.code().startsWith("EXEC_") || "MAINT_COST".equals(input.code()));
            }
        }
        db.queryForList(
                "select pg_advisory_xact_lock(hashtextextended(?,0))",
                "target/" + input.year() + "/" + input.code() + "/" + dimension);
        ReviewPolicy.Target previous = targets(input.year(), dimension).get(input.code());
        if (input.version() != (previous == null ? 0 : previous.version())) throw conflict();
        var id =
                db.queryForObject(
                        "insert into report.kpi_target(year,code,target,direction,version,created_by,dimension) values(?,?,?,?,?,?,?) returning id",
                        UUID.class,
                        input.year(),
                        input.code(),
                        input.value(),
                        input.direction(),
                        input.version() + 1,
                        who,
                        dimension);
        log("target", who, id);
        return Target.from(targets(input.year(), dimension).get(input.code()));
    }

    private Map<UUID, String> attributes(Set<UUID> ids, Map<UUID, Map<String, String>> data) {
        var levels = new HashMap<UUID, String>();
        if (ids.isEmpty()) return levels;
        db.query(
                "select * from report.v_equipment_attr where id=any(?::uuid[])",
                (org.springframework.jdbc.core.RowCallbackHandler)
                        r -> {
                            var id = r.getObject("id", UUID.class);
                            levels.put(id, r.getString("criticality"));
                            if (data == null) return;
                            var fields = data.computeIfAbsent(id, k -> new TreeMap<>());
                            if (r.getString("class_id") != null)
                                fields.put("class", r.getString("class_id"));
                            if (r.getString("criticality") != null)
                                fields.put("criticality", r.getString("criticality"));
                            if (r.getString("field_path") != null
                                    && r.getString("field_value") != null)
                                fields.put(
                                        "attr:"
                                                + r.getString("field_path")
                                                + Objects.toString(r.getString("unit_code"), ""),
                                        r.getString("field_value"));
                        },
                ids.stream().map(UUID::toString).collect(Collectors.joining(",", "{", "}")));
        return levels;
    }

    private static Set<UUID> machines(Collection<Fact> rows) {
        return rows.stream()
                .filter(f -> f.kind().equals("EQUIPMENT"))
                .map(Fact::id)
                .collect(Collectors.toSet());
    }

    Edition edition(UUID who, Range r, boolean interactive) {
        var data =
                trial.calculateFor(
                        who,
                        r.month(),
                        r.owner(),
                        r.unit(),
                        r.specialty(),
                        r.domain(),
                        r.equipment(),
                        interactive);
        var authorized = new TreeMap<>(data.sources());
        if (interactive
                && r.specialty() == null
                && r.domain() == null
                && r.unit() == null
                && r.equipment() == null
                && rights.has(who, "report:rpt:risk"))
            sources.riskFacts(who, r.owner(), r.month(), data.cutoff(), authorized);
        var facts = new ArrayList<>(authorized.values());
        var levels = attributes(machines(facts), null);
        var main =
                new HashSet<>(
                        List.of(
                                json.readValue(
                                        params.requiredValue("report.main-equipment.scope"),
                                        String[].class)));
        var metrics = ReportBook.complete(data, facts, levels, main);
        var closed = facts.stream().filter(f -> "CLOSED".equals(f.kind())).toList();
        boolean costProof =
                !closed.isEmpty()
                        && closed.stream()
                                .allMatch(
                                        f ->
                                                f.parent() != null
                                                        && authorized.containsKey(
                                                                "COST/" + f.parent())
                                                        && f.id().equals(
                                                                        authorized
                                                                                .get(
                                                                                        "COST/"
                                                                                                + f
                                                                                                        .parent())
                                                                                .parent())
                                                        && authorized
                                                                        .get("COST/" + f.parent())
                                                                        .amount()
                                                                != null);
        int year = r.month().getYear();
        var targets = targets(year, ReviewPolicy.dimension(r.unit(), r.specialty(), null));
        var config = definitions();
        var values =
                metrics.stream()
                        .filter(
                                m ->
                                        !config.containsKey(m.code())
                                                || config.get(m.code()).enabled())
                        .sorted(
                                Comparator.comparingInt(
                                        m ->
                                                config.containsKey(m.code())
                                                        ? config.get(m.code()).position()
                                                        : 0))
                        .map(
                                original -> {
                                    var def = config.get(original.code());
                                    var m =
                                            def == null
                                                    ? original
                                                    : new Metric(
                                                            original.code(),
                                                            def.label(),
                                                            original.formula(),
                                                            original.unit(),
                                                            original.numerator(),
                                                            original.denominator(),
                                                            original.value(),
                                                            original.note()
                                                                    + " · v"
                                                                    + def.version()
                                                                    + " "
                                                                    + def.note(),
                                                            original.contributions());
                                    if ("MAINT_COST".equals(m.code()) && !costProof)
                                        m =
                                                new Metric(
                                                        m.code(),
                                                        m.name(),
                                                        m.formula(),
                                                        m.unit(),
                                                        null,
                                                        null,
                                                        null,
                                                        "缺核定结案凭据，保留有权明细",
                                                        m.contributions());
                                    var t = targets.get(m.code());
                                    return new Indicator(
                                            m,
                                            Target.from(t),
                                            t == null ? null : t.missed(year, m.value()),
                                            ReviewPolicy.approved(m.code()) && m.value() != null);
                                })
                        .toList();
        return new Edition(
                "B13-19/2", r, data.cutoff(), values, authorized, data.manual(), data.exclusions());
    }

    Edition filter(Edition edition, List<String> codes, List<String> kinds) {
        var values =
                new ArrayList<>(
                        edition.indicators().stream()
                                .filter(v -> codes.contains(v.metric().code()))
                                .toList());
        if (kinds.contains("USAGE")) {
            var perOrg = new HashMap<String, Map<String, ReviewPolicy.Target>>();
            for (var metric : ReportBook.details(edition.sources().values())) {
                var root = metric.code().split("/", 2)[0];
                if (!"NET_USAGE".equals(root) && !codes.contains(root)) continue;
                var r = edition.range();
                if (!"NET_USAGE".equals(root)
                        && values.stream().noneMatch(i -> i.metric().code().equals(root))) continue;
                var target =
                        "NET_USAGE".equals(root)
                                ? null
                                : perOrg.computeIfAbsent(
                                                metric.code().split("/", 2)[1],
                                                key ->
                                                        targets(
                                                                r.month().getYear(),
                                                                ReviewPolicy.dimension(
                                                                        r.unit(),
                                                                        r.specialty(),
                                                                        UUID.fromString(key))))
                                        .get(root);
                values.add(
                        new Indicator(
                                metric,
                                Target.from(target),
                                target == null
                                        ? null
                                        : target.missed(r.month().getYear(), metric.value()),
                                metric.value() != null && ReviewPolicy.approved(root)));
            }
        }
        var needed =
                values.stream()
                        .flatMap(v -> v.metric().contributions().stream())
                        .map(Contribution::source)
                        .collect(Collectors.toSet());
        var rows = new TreeMap<String, Fact>();
        edition.sources()
                .forEach(
                        (k, f) -> {
                            if (needed.contains(k) || kinds.contains(f.kind())) rows.put(k, f);
                        });
        return new Edition(
                edition.edition(),
                edition.range(),
                edition.cutoff(),
                values,
                rows,
                kinds.contains("MANUAL") ? edition.manual() : List.of(),
                edition.exclusions());
    }

    public Edition sheet(String code, Range range) {
        UUID who = trial.actor("kpi:view");
        if ("kpis".equals(code)) return edition(who, range, true);
        var sheet =
                ReportBook.SHEETS.stream()
                        .filter(s -> s.code().equals(code))
                        .findFirst()
                        .orElseThrow(ReportDesk::missing);
        trial.actor("rpt:" + code);
        return filter(edition(who, range, true), sheet.indicators(), sheet.sources());
    }

    public Panel panel(UUID project, boolean home) {
        UUID who = trial.actor(home ? "kpi:view" : "dashboard:view");
        var r = new Range(today().withDayOfMonth(1), null, null, null, null, null);
        var all = edition(who, r, home);
        if (!who.equals(trial.actor(home ? "kpi:view" : "dashboard:view"))) throw missing();
        if (project != null
                && all.sources().values().stream()
                        .noneMatch(
                                f ->
                                        "PROJECT".equals(f.kind())
                                                && project.equals(f.id())
                                                && f.detail() != null
                                                && f.detail().startsWith("TURNAROUND/")))
            throw missing();
        var blocks =
                new ArrayList<>(
                        List.of(
                                json.readValue(
                                        params.requiredValue("report.dashboard.blocks"),
                                        String[].class)));
        if (blocks.remove("PERMIT_COUNT")) blocks.addAll(List.of("PERMIT_MAIN", "PERMIT_SPECIAL"));
        int seconds = params.requiredInteger("report.dashboard.interval-seconds");
        require(seconds > 0);
        var subset =
                filter(
                        all,
                        blocks,
                        home
                                ? List.of()
                                : List.of(
                                        "PROJECT",
                                        "WO",
                                        "INTERLOCK",
                                        "HAZARD_DUE",
                                        "EQUIPMENT",
                                        "COMPLIANCE"));
        return new Panel(
                ReviewPolicy.mode(project),
                project,
                seconds,
                subset,
                List.of("仅列可读原件", "有效主证和专项票均未取得原件，不能推断数量"));
    }

    public QueryResult run(QueryRequest input) {
        trial.actor("query:use");
        var edition = sheet("kpis", input.range());
        var query = input.query();
        var cells = new ArrayList<Map<String, String>>();
        var data = new HashMap<UUID, Map<String, String>>();
        var attrs = new TreeSet<String>();
        if ("EQUIPMENT".equals(query.dataset()))
            attributes(machines(edition.sources().values()), data);
        var sources = new TreeMap<String, Fact>();
        for (var f : edition.sources().values()) {
            if (!f.kind().equals(query.dataset())) continue;
            var row = new TreeMap<String, String>();
            row.put("source", f.key());
            sources.put(f.key(), f);
            row.put("day", f.occurred().atZoneSameInstant(ZONE).toLocalDate().toString());
            row.put("owner", f.owner().toString());
            if (f.unit() != null) row.put("unit", f.unit().toString());
            if (f.equipment() != null) row.put("equipment", f.equipment().toString());
            if (f.specialty() != null) row.put("specialty", f.specialty());
            if (f.domain() != null) row.put("domain", f.domain());
            if (f.state() != null) row.put("state", f.state());
            if (f.detail() != null) row.put("detail", f.detail());
            if (f.reference() != null) row.put("reference", f.reference());
            if (f.amount() != null) row.put("amount", f.amount().toPlainString());
            var custom = data.getOrDefault(f.id(), Map.of());
            row.putAll(custom);
            custom.keySet().stream().filter(k -> k.startsWith("attr:")).forEach(attrs::add);
            cells.add(row);
        }
        var result = query.run(cells, attrs);
        var used = result.stream().flatMap(b -> b.sources().stream()).collect(Collectors.toSet());
        sources.keySet().retainAll(used);
        return new QueryResult(result, attrs, sources);
    }

    public UUID save(StoreQuery form) {
        UUID who = trial.actor("query:use");
        run(form.request());
        if (form.role() != null && !roles.holds(who, form.role())) throw missing();
        var id =
                db.queryForObject(
                        "insert into report.saved_query(name,definition,shared_role,created_by) values(?,?::jsonb,?,?) returning id",
                        UUID.class,
                        form.name(),
                        json.writeValueAsString(form.request()),
                        form.role(),
                        who);
        log("query.saved", who, id);
        return id;
    }

    public List<PersonalQuery> saved() {
        UUID who = trial.actor("query:use");
        return db
                .query(
                        "select * from report.saved_query where active and (created_by=? or shared_role is not null) order by created_at desc",
                        (r, n) ->
                                new PersonalQuery(
                                        r.getObject("id", UUID.class),
                                        r.getString("name"),
                                        json.readValue(
                                                r.getString("definition"), QueryRequest.class),
                                        r.getObject("shared_role", UUID.class),
                                        who.equals(r.getObject("created_by", UUID.class))),
                        who)
                .stream()
                .filter(
                        q ->
                                q.own()
                                        || roles.holds(who, q.role())
                                                && q.request().range().owner() == null
                                                && q.request().range().equipment() == null
                                                && q.request().range().unit() == null
                                                && q.request().query().filter() == null)
                .toList();
    }

    public void remove(UUID id) {
        var who = trial.actor("query:use");
        if (db.update(
                        "update report.saved_query set active=false,updated_at=?,updated_by=?,version=version+1 where id=? and created_by=? and active",
                        OffsetDateTime.now(clock),
                        who,
                        id,
                        who)
                != 1) throw missing();
        log("query.removed", who, id);
    }

    public byte[] excel(QueryRequest form) {
        var result = run(form);
        log("query.export", trial.actor("query:use"), null);
        return Pivot.excel(result.groups());
    }

    public byte[] sheetExcel(String code, Range range) {
        var result = sheet(code, range);
        log("sheet.export", trial.actor("kpi:view"), null);
        return ReportFiles.workbook(result);
    }

    UUID targetId(String code, int year, int version) {
        trial.actor("target:edit");
        return db.queryForObject(
                "select id from report.kpi_target where code=? and year=? and dimension='' and version=?",
                UUID.class,
                code,
                year,
                version);
    }

    int deadline() {
        return params.requiredInteger("report.manual-fill.deadline-day");
    }
}
