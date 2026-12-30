package com.plant.eam.report.app;

import static com.plant.eam.report.app.ReportDesk.*;

import com.plant.eam.approval.api.*;
import com.plant.eam.audit.api.*;
import com.plant.eam.authz.api.*;
import com.plant.eam.common.*;
import com.plant.eam.common.security.*;
import com.plant.eam.config.api.*;
import com.plant.eam.iam.api.*;
import com.plant.eam.notify.api.*;
import com.plant.eam.org.api.*;
import com.plant.eam.print.api.ArchivePdfApi;
import com.plant.eam.report.api.TrialApi.*;
import com.plant.eam.report.app.ReportDesk.Range;
import com.plant.eam.report.domain.*;
import com.plant.eam.rule.api.*;
import jakarta.validation.constraints.*;
import java.time.*;
import java.util.*;
import java.util.stream.Collectors;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import tools.jackson.databind.*;

@Service
@Transactional
@NoDataScope(reason = "按当前任职和动作权限逐件核对原件范围，系统回执仅按绑定来源和持久化版本办理")
public class MonthlyReports {
    private final JdbcTemplate db;
    private final ReportDesk desk;
    private final TrialService trial;
    private final UserScopeApi scopes;
    private final DataScopeChecker access;
    private final PermissionApi rights;
    private final ApprovalService approval;
    private final ApprovalCompletionProofApi proofs;
    private final RuleEngine rules;
    private final ObjectMapper json;
    private final Clock clock;
    private final NotifyApi notices;
    private final ObjectProvider<ArchivePdfApi> pdf;
    private final NumberingApi numbers;

    public MonthlyReports(
            JdbcTemplate db,
            ReportDesk desk,
            TrialService trial,
            UserScopeApi scopes,
            DataScopeChecker access,
            PermissionApi rights,
            ApprovalService approval,
            ApprovalCompletionProofApi proofs,
            RuleEngine rules,
            ObjectMapper json,
            Clock clock,
            NotifyApi notices,
            ObjectProvider<ArchivePdfApi> pdf,
            NumberingApi numbers) {
        this.db = db;
        this.desk = desk;
        this.trial = trial;
        this.scopes = scopes;
        this.access = access;
        this.rights = rights;
        this.approval = approval;
        this.proofs = proofs;
        this.rules = rules;
        this.json = json;
        this.clock = clock;
        this.notices = notices;
        this.pdf = pdf;
        this.numbers = numbers;
    }

    @io.swagger.v3.oas.annotations.media.Schema(name = "ReportGenerateReport")
    public record GenerateReport(
            @NotNull @jakarta.validation.Valid Range range, @NotBlank String kind) {}

    @io.swagger.v3.oas.annotations.media.Schema(name = "ReportReportEdit")
    public record ReportEdit(
            int version, @Size(max = 5000) String analysis, @Size(max = 5000) String suggestions) {}

    @io.swagger.v3.oas.annotations.media.Schema(name = "ReportReportBasis")
    public record ReportBasis(
            Edition edition, String analysis, String suggestions, List<String> unresolved) {}

    @io.swagger.v3.oas.annotations.media.Schema(name = "ReportMonthlyVersion")
    public record MonthlyVersion(
            UUID id,
            String number,
            String kind,
            String status,
            int version,
            String fingerprint,
            ReportBasis basis,
            boolean changed,
            List<String> availableActions) {}

    @io.swagger.v3.oas.annotations.media.Schema(name = "ReportReportRef")
    public record ReportRef(
            UUID id, String number, String kind, LocalDate month, String status, int version) {}

    private record Header(
            UUID id,
            String number,
            String kind,
            Range range,
            String status,
            int version,
            UUID creator) {}

    private record Snapshot(ReportBasis basis, String digest) {}

    private static final Map<String, List<String>> TYPES =
            Map.of(
                    "EQUIPMENT",
                            List.of(
                                    "two-rate",
                                    "failure-analysis",
                                    "orders",
                                    "plan",
                                    "pm",
                                    "specialty",
                                    "maint-cost",
                                    "hazard",
                                    "permit",
                                    "runtime"),
                    "HAZARD", List.of("hazard"),
                    "CONTRACTOR_PERF", List.of("exec-unit-perf"));
    private static final String DOC = "MONTHLY_REPORT";

    private OffsetDateTime now() {
        return OffsetDateTime.now(clock);
    }

    private Header header(java.sql.ResultSet r, int n) throws java.sql.SQLException {
        return new Header(
                r.getObject("id", UUID.class),
                r.getString("doc_no"),
                r.getString("kind"),
                new Range(
                        r.getObject("month", LocalDate.class),
                        r.getObject("owner_org_id", UUID.class),
                        null,
                        r.getString("specialty_code"),
                        r.getString("domain_code"),
                        null),
                r.getString("status"),
                r.getInt("version"),
                r.getObject("created_by", UUID.class));
    }

    private Header load(UUID id, boolean write) {
        var who = trial.actor(write ? "monthly:edit" : "monthly:view");
        if (write) access.requireWrite(DOC, id);
        access.requireRead(DOC, id);
        var h =
                db
                        .query(
                                write
                                        ? "select * from report.monthly_report where id=? for update"
                                        : "select * from report.monthly_report where id=?",
                                this::header,
                                id)
                        .stream()
                        .findFirst()
                        .orElseThrow(ReportDesk::missing);
        scope(who, h.range(), write);
        return h;
    }

    private void scope(UUID who, Range r, boolean write) {
        if (!trial.eligible(who, "report:kpi:view") || !trial.eligible(who, "report:monthly:view"))
            throw missing();
        trial.check(who, r.owner(), r.specialty(), r.domain(), false);
        if (write) trial.check(who, r.owner(), r.specialty(), r.domain(), true);
        var scope =
                new DocumentScope(Set.of(r.owner()), r.specialty(), r.domain(), true, true, true);
        if (!scopes.scopeOf(who, DOC, false).includesDocument(null, scope, false)
                || write
                        && (!trial.eligible(who, "report:monthly:edit")
                                || !scopes.scopeOf(who, DOC, true)
                                        .includesDocument(null, scope, true))) throw missing();
    }

    private ReportBasis capture(
            UUID who, Header h, String analysis, String suggestions, boolean interactive) {
        var all = desk.edition(who, h.range(), interactive);
        var sheets =
                ReportBook.SHEETS.stream()
                        .filter(s -> TYPES.get(h.kind()).contains(s.code()))
                        .toList();
        var codes = sheets.stream().flatMap(s -> s.indicators().stream()).distinct().toList();
        var kinds = new ArrayList<>(sheets.stream().flatMap(s -> s.sources().stream()).toList());
        kinds.add("MANUAL");
        var edition = desk.filter(all, codes, kinds);
        var problems = new ArrayList<String>();
        for (var code : codes) {
            var metric =
                    edition.indicators().stream()
                            .filter(v -> code.equals(v.metric().code()))
                            .findFirst();
            if (metric.isEmpty() || !metric.get().verified()) problems.add(code + " 缺原件或口径尚未核准");
        }
        if (edition.sources().values().stream()
                .anyMatch(
                        f ->
                                !"MANUAL".equals(f.kind())
                                        && f.received() != null
                                        && !f.received()
                                                .isBefore(
                                                        h.range()
                                                                .month()
                                                                .plusMonths(1)
                                                                .atStartOfDay(ZONE)
                                                                .toOffsetDateTime())))
            problems.add("跨月迟传或事后修订须先核实");
        if ("CONTRACTOR_PERF".equals(h.kind())) {
            var closed =
                    edition.sources().values().stream()
                            .filter(f -> f.kind().equals("CLOSED"))
                            .toList();
            if (edition.indicators().stream()
                    .anyMatch(
                            i ->
                                    i.metric().code().contains("/")
                                            && !i.metric().code().startsWith("NET_USAGE/")
                                            && !i.verified())) problems.add("存在执行单位缺少分项核定依据");
            if (closed.isEmpty()
                    || closed.stream()
                            .anyMatch(
                                    f ->
                                            f.state() == null
                                                    || f.parent() == null
                                                    || !edition.sources()
                                                            .containsKey("COST/" + f.parent())))
                problems.add("缺少执行单位或对应核定完工凭据");
        }
        return new ReportBasis(edition, analysis, suggestions, List.copyOf(problems));
    }

    private String digest(ReportBasis basis) {
        var e = basis.edition();
        // 截止时刻单独保存。固定排序和 JSONB 规范化使同一次来源重读可比。
        var values = new TreeMap<String, String>();
        values.put("edition", e.edition());
        values.put("range", json.writeValueAsString(e.range()));
        values.put("analysis", basis.analysis());
        values.put("suggestions", basis.suggestions());
        values.put("issues", json.writeValueAsString(basis.unresolved()));
        for (var v : e.indicators()) {
            var m = v.metric();
            values.put(
                    "metric/" + m.code(),
                    json.writeValueAsString(
                            List.of(
                                    m.name(),
                                    m.formula(),
                                    m.unit(),
                                    m.note(),
                                    Objects.toString(m.value(), ""),
                                    Objects.toString(v.target(), ""),
                                    v.verified())));
            for (var line : m.contributions())
                values.put(m.code() + "/" + line.source(), json.writeValueAsString(line));
        }
        e.sources().forEach((k, f) -> values.put(k, json.writeValueAsString(f)));
        for (var entry : e.manual())
            values.put("fill/" + entry.id(), json.writeValueAsString(entry.input()));
        return ReviewPolicy.digest(values);
    }

    private Snapshot snapshot(Header h) {
        return db.query(
                        "select payload,digest from report.monthly_revision where report_id=? and version=?",
                        (r, n) ->
                                new Snapshot(
                                        json.readValue(r.getString(1), ReportBasis.class),
                                        r.getString(2)),
                        h.id(),
                        h.version())
                .getFirst();
    }

    private void append(UUID who, Header h, int version, ReportBasis basis) {
        db.update(
                "insert into report.monthly_revision(report_id,version,payload,digest,created_by) values(?,?,?::jsonb,?,?)",
                h.id(),
                version,
                json.writeValueAsString(basis),
                digest(basis),
                who);
    }

    private UUID create(UUID who, GenerateReport request, boolean interactive) {
        var r = request.range();
        require(
                TYPES.containsKey(request.kind())
                        && r.month().getDayOfMonth() == 1
                        && r.unit() == null
                        && r.equipment() == null
                        && r.month().isBefore(desk.today().withDayOfMonth(1)));
        scope(who, r, true);
        trial.mutex(r.month(), r.owner(), r.specialty(), r.domain());
        var existing =
                db.queryForList(
                        """
            select id from report.monthly_report where month=? and owner_org_id=? and specialty_code=? and domain_code=? and kind=?
            """,
                        UUID.class,
                        r.month(),
                        r.owner(),
                        r.specialty(),
                        r.domain(),
                        request.kind());
        if (!existing.isEmpty()) return existing.getFirst();
        var no = numbers.next(DOC, Map.of());
        var h =
                db.query(
                                """
            insert into report.monthly_report(doc_no,kind,month,owner_org_id,specialty_code,domain_code,status,created_by)
            values(?,?,?,?,?,?,'DRAFT',?) returning *
            """,
                                this::header,
                                no,
                                request.kind(),
                                r.month(),
                                r.owner(),
                                r.specialty(),
                                r.domain(),
                                who)
                        .getFirst();
        append(who, h, 0, capture(who, h, "", "", interactive));
        desk.log("monthly.generated", who, h.id());
        message(who, h.id(), "draft-ready", "月报草稿已生成");
        return h.id();
    }

    public MonthlyVersion generate(GenerateReport form) {
        return read(create(trial.actor("monthly:edit"), form, true));
    }

    private void message(UUID user, UUID id, String event, String title) {
        notices.publish(
                new NotifyCommand(
                        user, "report.monthly." + event, "RESULT", title, "请登录报表查看有权内容", DOC, id));
    }

    private ReportBasis current(UUID who, Header h, Snapshot saved) {
        var prior = saved.basis();
        var next = capture(who, h, prior.analysis(), prior.suggestions(), true);
        // 原单现况可以变化，但任何一个原件不再可读时，不得返回历史汇总。
        if (!containsOriginals(prior.edition().sources(), next.edition().sources()))
            throw missing();
        return next;
    }

    static boolean containsOriginals(Map<String, Fact> previous, Map<String, Fact> live) {
        return previous.keySet().stream()
                .allMatch(k -> k.startsWith("MANUAL/") || live.containsKey(k));
    }

    private boolean visible(UUID who, Header h) {
        var r = h.range();
        var doc = new DocumentScope(Set.of(r.owner()), r.specialty(), r.domain(), true, true, true);
        if (!access.canRead(DOC, h.id())
                || !scopes.scopeOf(who, DOC, false).includesDocument(null, doc, false)
                || !scopes.scopeOf(who, "REPORT", false).includesDocument(null, doc, false))
            return false;
        var saved = snapshot(h).basis().edition().sources();
        var live =
                trial.calculateFor(
                                who,
                                r.month(),
                                r.owner(),
                                null,
                                r.specialty(),
                                r.domain(),
                                null,
                                true)
                        .sources();
        return containsOriginals(saved, live);
    }

    public List<ReportRef> list() {
        UUID who = trial.actor("monthly:view");
        trial.actor("kpi:view");
        return db
                .query(
                        "select * from report.monthly_report order by month desc,created_at desc",
                        this::header)
                .stream()
                .filter(h -> visible(who, h))
                .map(
                        h ->
                                new ReportRef(
                                        h.id(),
                                        h.number(),
                                        h.kind(),
                                        h.range().month(),
                                        h.status(),
                                        h.version()))
                .toList();
    }

    public MonthlyVersion read(UUID id) {
        var h = load(id, false);
        var who = trial.actor("kpi:view");
        var snap = snapshot(h);
        var current = current(who, h, snap);
        boolean changed = !digest(current).equals(snap.digest());
        var actions = new ArrayList<String>();
        if ("PUBLISHED".equals(h.status())) actions.addAll(List.of("pdf", "word"));
        else if (rights.has(who, "report:monthly:edit")) {
            if ("DRAFT".equals(h.status())) {
                actions.addAll(List.of("save", "regenerate"));
                if (!changed && snap.basis().unresolved().isEmpty()) actions.add("submit");
            }
            if ("APPROVED".equals(h.status())) actions.add(changed ? "regenerate" : "publish");
        }
        return new MonthlyVersion(
                id,
                h.number(),
                h.kind(),
                h.status(),
                h.version(),
                snap.digest(),
                snap.basis(),
                changed,
                actions);
    }

    public MonthlyVersion step(UUID id, String action, ReportEdit input) {
        var who = trial.actor("monthly:edit");
        var h = load(id, true);
        var r = h.range();
        if (h.version() != input.version()) throw conflict();
        trial.mutex(r.month(), r.owner(), r.specialty(), r.domain());
        var snap = snapshot(h);
        var prior = snap.basis();
        var fresh = current(who, h, snap);
        boolean unchanged = snap.digest().equals(digest(fresh));
        int revision = h.version();
        String status = h.status();
        if ("DRAFT".equals(status) && Set.of("save", "regenerate").contains(action)
                || "APPROVED".equals(status) && !unchanged && "regenerate".equals(action)) {
            var edited =
                    "save".equals(action)
                            ? new ReportBasis(
                                    prior.edition(),
                                    Objects.toString(input.analysis(), ""),
                                    Objects.toString(input.suggestions(), ""),
                                    prior.unresolved())
                            : fresh;
            append(who, h, ++revision, edited);
            status = "DRAFT";
        } else if ("DRAFT".equals(status)
                && "submit".equals(action)
                && unchanged
                && prior.unresolved().isEmpty()) {
            var pin = rules.pin(List.of("RPT_MONTHLY_FLOW")).get("RPT_MONTHLY_FLOW");
            Map<String, Object> facts = new HashMap<>();
            facts.put("report.type", h.kind());
            var flow =
                    rules.evaluateAndLog("RPT_MONTHLY_FLOW", pin, new Facts(facts), DOC, id)
                            .outputs()
                            .get("flowCode");
            if (!(flow instanceof String code) || code.isBlank()) throw conflict();
            facts.put("ownerOrgId", r.owner());
            facts.put("report.digest", snap.digest());
            var instance =
                    approval.start(
                            new StartApproval(
                                    DOC, id, h.number(), "月报审核", "APPROVAL", code, facts, who));
            db.update(
                    "insert into report.review(report_id,revision,rule_id,instance_id,created_by) values(?,?,?,?,?)",
                    id,
                    revision,
                    pin,
                    instance,
                    who);
            status = "PENDING_REVIEW";
        } else if ("publish".equals(action)
                && ReviewPolicy.publishable(status, unchanged, prior.unresolved().isEmpty())) {
            if (!Boolean.TRUE.equals(
                    db.queryForObject(
                            """
                select exists(select 1 from report.review where report_id=? and revision=? and result='APPROVED' and completion_id is not null)
                """,
                            Boolean.class,
                            id,
                            revision))) throw conflict();
            trial.lock(
                    r.month(),
                    r.owner(),
                    r.specialty(),
                    r.domain(),
                    prior.edition().manual().stream()
                            .collect(Collectors.toMap(ManualEntry::id, ManualEntry::version)));
            status = "PUBLISHED";
        } else throw conflict();
        if (db.update(
                        "update report.monthly_report set status=?,version=?,updated_by=?,updated_at=? where id=? and version=? and status=?",
                        status,
                        revision,
                        who,
                        now(),
                        id,
                        h.version(),
                        h.status())
                != 1) throw conflict();
        if ("PUBLISHED".equals(status)) {
            for (var indicator : prior.edition().indicators()) {
                var m = indicator.metric();
                if (db.update(
                                """
                    insert into report.kpi_value(kpi_code,period_kind,period,dim_type,dim_key,value,numerator,denominator,
                        frozen,computed_at,edition,report_id,revision)
                    values(?,'MONTH',?,'MONTHLY_REPORT',?,?,?,?,true,?,?,?,?)
                    """,
                                m.code(),
                                YearMonth.from(r.month()).toString(),
                                id.toString(),
                                m.value(),
                                m.numerator(),
                                m.denominator(),
                                prior.edition().cutoff(),
                                prior.edition().edition(),
                                id,
                                revision)
                        != 1) throw conflict();
            }
            var rendered = pdf.getObject().renderPublished(DOC, id);
            var word = ReportFiles.word(h.number(), prior);
            if (rendered.bytes().length == 0
                    || !snap.digest().equals(digest(current(who, h, snap)))) throw conflict();
            db.update(
                    "insert into report.archive(report_id,revision,pdf,word,template_version,created_by) values(?,?,?,?,?,?)",
                    id,
                    revision,
                    rendered.bytes(),
                    word,
                    rendered.templateVersion(),
                    who);
            for (var user : rights.usersWithPermission("report:monthly:view", r.owner()))
                if (scopes.canReadForDelivery(user.id(), DOC, id)
                        && trial.eligible(user.id(), "report:kpi:view"))
                    message(user.id(), id, "published", "月报已发布");
        }
        desk.log("monthly." + action, who, id);
        return read(id);
    }

    public byte[] download(UUID id, String kind) {
        var version = read(id);
        if (!version.availableActions().contains(kind) || !Set.of("word", "pdf").contains(kind))
            throw missing();
        var data =
                db.queryForObject(
                        "select case when ?='pdf' then pdf else word end from report.archive where report_id=? and revision=?",
                        byte[].class,
                        kind,
                        id,
                        version.version());
        if (!visible(trial.actor("monthly:view"), load(id, false))) throw missing();
        desk.log("monthly.download", trial.actor("monthly:view"), id);
        return data;
    }

    @org.springframework.modulith.events.ApplicationModuleListener(
            condition =
                    ApprovalDelivery.REPLAY_OR
                            + "#p0.docType() == 'MONTHLY_REPORT' and #p0.gateCode() == 'APPROVAL'")
    public void completed(ApprovalCompleted event) {
        if (!DOC.equals(event.docType())
                || !"APPROVAL".equals(event.gateCode())
                || event.result() == null) return;
        var rows =
                db.query(
                        """
            select m.* from report.monthly_report m join report.review a on a.report_id=m.id and a.revision=m.version
            where m.id=? and m.status='PENDING_REVIEW' and a.instance_id=? and a.result is null for update of m,a
            """,
                        this::header,
                        event.docId(),
                        event.instanceId());
        if (rows.isEmpty()) return;
        var h = rows.getFirst();
        var proof = proofs.prove(event).orElseThrow(ReportDesk::conflict);
        proof.verify();
        boolean approved = event.result() == ApprovalResult.APPROVED;
        db.update(
                "update report.review set result=?,completion_id=?,version=version+1,updated_at=? where instance_id=?",
                event.result().name(),
                proof.completionId(),
                now(),
                event.instanceId());
        if (!approved) append(h.creator(), h, h.version() + 1, snapshot(h).basis());
        db.update(
                "update report.monthly_report set status=?,version=?,updated_at=? where id=?",
                approved ? "APPROVED" : "DRAFT",
                approved ? h.version() : h.version() + 1,
                now(),
                h.id());
        desk.log("monthly.review", null, h.id());
        proof.verify();
    }

    public void monthly() {
        var month = desk.today().withDayOfMonth(1).minusMonths(1);
        var templates =
                db.query(
                        """
            select distinct on(kind,owner_org_id,specialty_code,domain_code) * from report.monthly_report where month<?
            order by kind,owner_org_id,specialty_code,domain_code,month desc
            """,
                        this::header,
                        month);
        for (var h : templates) {
            var r = h.range();
            var who = h.creator();
            var doc =
                    new DocumentScope(
                            Set.of(r.owner()), r.specialty(), r.domain(), true, true, true);
            if (!trial.eligible(who, "report:monthly:edit")
                    || !trial.eligible(who, "report:kpi:view")
                    || !trial.eligible(who, "report:monthly:view")
                    || List.of(DOC, "REPORT").stream()
                            .anyMatch(
                                    type ->
                                            !scopes.scopeOf(who, type, true)
                                                            .includesDocument(null, doc, true)
                                                    || !scopes.scopeOf(who, type, false)
                                                            .includesDocument(null, doc, false)))
                continue;
            create(
                    who,
                    new GenerateReport(
                            new Range(month, r.owner(), null, r.specialty(), r.domain(), null),
                            h.kind()),
                    false);
        }
    }

    public void notifyMissing() {
        var today = desk.today();
        if (today.getDayOfMonth() <= desk.deadline()) return;
        var month = today.withDayOfMonth(1).minusMonths(1);
        var headers =
                db.query(
                        """
            select * from report.monthly_report m where kind='EQUIPMENT' and status='DRAFT' and month=?
            and not exists(select 1 from report.period_lock l where l.month=m.month and l.owner_org_id=m.owner_org_id
                and l.specialty_code=m.specialty_code and l.domain_code=m.domain_code)
            """,
                        this::header,
                        month);
        for (var h : headers) {
            var r = h.range();
            var scope =
                    new DocumentScope(
                            Set.of(r.owner()), r.specialty(), r.domain(), true, true, true);
            for (var user : rights.usersWithPermission("report:manual:fill", r.owner())) {
                var who = user.id();
                if (!trial.eligible(who, "report:kpi:view")
                        || !trial.eligible(who, "report:manual:fill")
                        || !trial.eligible(who, "report:monthly:view")
                        || !scopes.canReadForDelivery(who, DOC, h.id())
                        || !scopes.scopeOf(who, "REPORT", true).includesDocument(null, scope, true)
                        || !scopes.scopeOf(who, "REPORT", false)
                                .includesDocument(null, scope, false)) continue;
                var filled =
                        trial.manualFor(who, month, r.owner(), r.specialty(), r.domain()).stream()
                                .map(v -> v.input().kind())
                                .toList();
                if (filled.containsAll(List.of("INST_USAGE_RATE", "INST_CONTROL_RATE"))) continue;
                if (db.update(
                                "insert into report.manual_reminder(report_id,recipient) values(?,?) on conflict do nothing",
                                h.id(),
                                who)
                        == 1)
                    notices.publish(
                            new NotifyCommand(
                                    who,
                                    "report.monthly.overdue",
                                    "DUE",
                                    "月报补录待核",
                                    "请登录查看有权的补录事项",
                                    DOC,
                                    h.id()));
            }
        }
    }

    private void trialValues(
            String key,
            String kind,
            String period,
            String edition,
            OffsetDateTime cutoff,
            List<Metric> metrics) {
        for (var m : metrics)
            db.update(
                    """
            insert into report.kpi_value(kpi_code,period_kind,period,dim_type,dim_key,value,numerator,denominator,computed_at,edition)
            values(?,?,?,'SCOPED_TRIAL',?,?,?,?,?,?)
            on conflict(kpi_code,period_kind,period,dim_type,dim_key) do update set value=excluded.value,
                numerator=excluded.numerator,denominator=excluded.denominator,computed_at=excluded.computed_at,edition=excluded.edition
            where not report.kpi_value.frozen and report.kpi_value.computed_at<excluded.computed_at
            """,
                    m.code(),
                    kind,
                    period,
                    key,
                    m.value(),
                    m.numerator(),
                    m.denominator(),
                    cutoff,
                    edition);
    }

    public void nightly() {
        var day = desk.today().minusDays(1);
        var templates =
                db.query(
                        """
            select distinct on(created_by,owner_org_id,specialty_code,domain_code) * from report.monthly_report
            order by created_by,owner_org_id,specialty_code,domain_code,month desc,id
            """,
                        this::header);
        for (var h : templates) {
            var who = h.creator();
            var scope = h.range();
            var doc =
                    new DocumentScope(
                            Set.of(scope.owner()),
                            scope.specialty(),
                            scope.domain(),
                            true,
                            true,
                            true);
            if (!trial.eligible(who, "report:kpi:view")
                    || !trial.eligible(who, "report:monthly:edit")
                    || !trial.eligible(who, "report:monthly:view")
                    || !scopes.canReadForDelivery(who, DOC, h.id())
                    || !scopes.scopeOf(who, "REPORT", false).includesDocument(null, doc, false))
                continue;
            var key =
                    ReviewPolicy.calculationKey(
                            who, scope.owner(), scope.specialty(), scope.domain());
            var daily = trial.yesterday(who, day, scope.owner(), scope.specialty(), scope.domain());
            trialValues(
                    key, "DAY", day.toString(), daily.edition(), daily.cutoff(), daily.metrics());
            var range =
                    new Range(
                            day.withDayOfMonth(1),
                            scope.owner(),
                            null,
                            scope.specialty(),
                            scope.domain(),
                            null);
            var result = desk.edition(who, range, false);
            trialValues(
                    key,
                    "MONTH",
                    YearMonth.from(day).toString(),
                    result.edition(),
                    result.cutoff(),
                    result.indicators().stream().map(Indicator::metric).toList());
        }
    }
}
