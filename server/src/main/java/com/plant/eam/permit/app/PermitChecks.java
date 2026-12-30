package com.plant.eam.permit.app;

import static com.plant.eam.permit.app.PermitStore.*;
import static com.plant.eam.permit.domain.PermitHistory.*;
import static com.plant.eam.permit.domain.PermitRules.*;

import com.plant.eam.approval.api.*;
import com.plant.eam.asset.api.*;
import com.plant.eam.audit.api.*;
import com.plant.eam.authz.api.*;
import com.plant.eam.common.*;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.*;
import com.plant.eam.config.api.*;
import com.plant.eam.contractor.api.*;
import com.plant.eam.feature.api.*;
import com.plant.eam.iam.api.*;
import com.plant.eam.lifecycle.api.*;
import com.plant.eam.maint.api.*;
import com.plant.eam.maint.api.WorkSiteApi.WorkSite;
import com.plant.eam.notify.api.*;
import com.plant.eam.org.api.*;
import com.plant.eam.permit.api.PermitModel.*;
import com.plant.eam.rule.api.*;
import com.plant.eam.specialty.api.*;
import com.plant.eam.specialty.api.EnergyApi.*;
import java.time.*;
import java.util.*;
import java.util.stream.Collectors;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import tools.jackson.databind.*;

@Service
@Transactional(noRollbackFor = BizException.class)
@NoDataScope(reason = "按当前任职和动作权限逐件核对原件范围，系统回执仅按绑定来源和持久化版本办理")
public class PermitChecks {
    // 已核准的外壁动火须同时覆盖设备内部与动火点周围，两处不可合并。
    private static final int INSIDE_AND_OUTSIDE_POINTS = 2;

    private final PermitStore s;
    private final OrgQueryApi org;
    private final QualificationApi quals;
    private final EquipmentApi assets;
    private final EquipmentOccurrenceApi occurrences;
    private final SiteEvidenceApi site;
    private final ProjectAdmissionApi admission;
    private final UserQueryApi users;
    private final EntryPresenceQuery entry;
    private final ContractorQualificationApi contractors;
    private final EquipmentInspectionApi inspections;
    private final RadiationApi radiation;
    private final MeterValidityApi meters;
    private final EnergyApi energy;
    private final PermitSigning signing;
    private final ObjectProvider<com.plant.eam.specialty.spi.ProjectSiteSource> project;

    public PermitChecks(
            PermitStore s,
            OrgQueryApi org,
            QualificationApi quals,
            EquipmentApi assets,
            EquipmentOccurrenceApi occurrences,
            SiteEvidenceApi site,
            ProjectAdmissionApi admission,
            UserQueryApi users,
            EntryPresenceQuery entry,
            ContractorQualificationApi contractors,
            EquipmentInspectionApi inspections,
            RadiationApi radiation,
            MeterValidityApi meters,
            EnergyApi energy,
            PermitSigning signing,
            ObjectProvider<com.plant.eam.specialty.spi.ProjectSiteSource> project) {
        this.s = s;
        this.org = org;
        this.quals = quals;
        this.assets = assets;
        this.occurrences = occurrences;
        this.site = site;
        this.admission = admission;
        this.users = users;
        this.entry = entry;
        this.contractors = contractors;
        this.inspections = inspections;
        this.radiation = radiation;
        this.meters = meters;
        this.energy = energy;
        this.signing = signing;
        this.project = project;
    }

    public SiteEvidenceApi.Proof proof(PermitFile f, UUID subject, String kind) {
        return site.read(f.equipment, f.location, subject, kind)
                .orElseThrow(() -> blocked("缺少有效的核准原件 " + kind));
    }

    public void validate(PermitPlan p) {
        check(
                p != null
                        && p.order() != null
                        && filled(p.task())
                        && filled(p.scheme())
                        && filled(p.emergency())
                        && filled(p.notice())
                        && filled(p.scope())
                        && p.start() != null
                        && p.end() != null
                        && p.shiftEnd() != null
                        && p.start().isBefore(p.end())
                        && p.start().isBefore(p.shiftEnd())
                        && p.end().isAfter(s.now())
                        && p.jha() != null
                        && !p.jha().isEmpty()
                        && p.works() != null
                        && p.works().stream()
                                .allMatch(v -> v != null && filled(v.type()) && filled(v.grade()))
                        && p.machines() != null
                        && p.people() != null
                        && p.points() != null
                        && p.documents() != null
                        && p.choices() != null
                        && p.reasons() != null
                        && p.gases() != null
                        && p.gases().stream()
                                .allMatch(
                                        g ->
                                                g != null
                                                        && filled(g.type())
                                                        && filled(g.point())
                                                        && filled(g.item())
                                                        && filled(g.medium())
                                                        && filled(g.unit())
                                                        && g.high() != null
                                                        && g.minutes() > 0)
                        && p.jha().stream()
                                .allMatch(
                                        r ->
                                                filled(r.step())
                                                        && filled(r.hazard())
                                                        && filled(r.consequence())
                                                        && filled(r.control())),
                "请补齐任务、预约、方案、应急、告知和逐步危害分析");
        check(
                p.points().stream()
                                .allMatch(
                                        v ->
                                                filled(v.point())
                                                        && filled(v.method())
                                                        && filled(v.verify())
                                                        && filled(v.kind())
                                                        && (!"POWER".equals(v.kind())
                                                                || filled(v.circuit())
                                                                        && v.document() != null))
                        && p.points().stream().map(PermitPoint::point).distinct().count()
                                == p.points().size()
                        && new HashSet<>(p.documents()).size() == p.documents().size(),
                "隔离点或关联单缺失、重复");
        check(
                "URGENT".equals(p.urgency())
                        ? day(p.start()).equals(day(s.now()))
                        : "NORMAL".equals(p.urgency()) && day(p.start()).isAfter(day(s.now())),
                "常规提前预约，紧急当日须核准");
    }

    public PermitFile draft(PermitPlan p, WorkSite work, EquipmentRef e, CurrentUser u) {
        validate(p);
        check(
                e.locationId() != null
                        && e.locationId().equals(work.location())
                        && work.owner().equals(e.ownerOrgId())
                        && u.orgUnitId().equals(work.owner()),
                "属地、设备或位置不一致");
        s.allowNew(u, e);
        var f = new PermitFile();
        f.plan = p;
        f.owner = work.owner();
        f.equipment = e.id();
        f.equipmentName = e.name();
        f.location = work.location();
        f.locationName = e.tagNo();
        f.installation = work.installation();
        f.applicant = u.personId();
        f.creator = u.id();
        f.policy = s.policy();
        f.policyVersion = f.policy.revision();
        f.created = s.now();
        f.status = "DRAFT";
        var basis = site.read(e.id(), f.location, p.order(), "WORK_SCOPE").orElse(null);
        String upgrade =
                basis != null && basis.facts().path("upgrade").asBoolean(false)
                        ? basis.facts().path("hotTier").asText()
                        : null;
        f.parts = classify(p, f.policy, upgrade);
        f.tier = tier(f.parts);
        f.deadline =
                deadline(
                        earlier(p.end(), p.start().plus(Duration.ofHours(f.policy.hours()))),
                        f.parts);
        check(s.now().isBefore(f.deadline), "原时限已过，请重新申请");
        if ("INTERNAL".equals(p.mode())) {
            f.roster.addAll(p.people());
            check(
                    f.roster.stream().allMatch(v -> v.person() != null && filled(v.role()))
                            && f.roster.stream().distinct().count() == f.roster.size(),
                    "逐人登记岗位，禁止重复");
            var guard = role(f, "GUARD");
            check(!guard.equals(role(f, "LEADER")) && !guard.equals(u.personId()), "监护与申请、负责人分人");
            f.approvals.addAll(steps(f));
            if (has(f, "LIFT"))
                check(
                        p.machines().stream().anyMatch(v -> v.asset() != null || v.pass() != null),
                        "请申报起重机械");
            machines(f, false);
            f.radiation = near(f);
        } else
            check(
                    Set.of("EXTERNAL", "EXEMPT").contains(p.mode()) && filled(p.external()),
                    "请关联外部原票或核准免办清单");
        return f;
    }

    private List<UUID> near(PermitFile f) {
        return radiation.nearby(f.location).stream()
                .map(RadiationApi.RadSourceRef::id)
                .sorted()
                .toList();
    }

    public void machines(PermitFile f, boolean approved) {
        var serials = new HashSet<String>();
        for (var m : f.plan.machines()) {
            check(
                    filled(m.serial())
                            && serials.add(m.serial())
                            && members(f).contains(m.operator()),
                    "机具须逐台关联操作人员");
            if (m.asset() != null) {
                var machine = assets.get(m.asset());
                check(
                        !machine.usageBlocked() && m.serial().equals(machine.equipCode()),
                        "机具禁用或编号不匹配");
                if (machine.specialEquipment() || has(f, "LIFT")) {
                    var ref = inspections.basis(m.asset());
                    check(
                            ref != null
                                    && ref.registration() != null
                                    && usable(ref.blocked(), ref.due(), day(s.now()))
                                    && "RECORDED".equals(ref.evidence())
                                    && ref.outstanding().isEmpty()
                                    && !ref.certificates().isEmpty(),
                            "起重机械检验原件缺失、过期或禁用");
                }
            } else {
                check(m.company() != null && m.pass() != null && m.line() != null, "缺少入厂物资单");
                var ref = admission.machine(m.pass(), m.line(), m.company());
                check(
                        m.serial().equals(ref.serial())
                                && ref.received().signum() > 0
                                && ref.remaining().signum() > 0,
                        "实收机具不符或已出厂");
            }
            if (approved) {
                var doc = proof(f, m.asset() == null ? m.line() : m.asset(), "MACHINE").facts();
                check(
                        m.serial().equals(doc.path("serial").asText())
                                && doc.path("inspected").asBoolean(false)
                                && doc.path("applicable").asBoolean(false)
                                && m.operator().toString().equals(doc.path("operator").asText())
                                && done(f, "inspect", m.serial())
                                && done(f, "allow", m.serial()),
                        "机具未查验准用或需更换重验");
            }
        }
    }

    public void person(PermitFile f, PermitPerson p) {
        var cert = f.policy.quals().get(p.role());
        var date = day(s.now());
        if (p.company() == null) {
            check(
                    users.userOfPerson(p.person()).filter(UserRef::active).isPresent()
                            && "ACTIVE".equals(org.person(p.person()).status())
                            && (cert == null || quals.isValid(p.person(), cert, date, f.location)),
                    "人员在职状态或资格无效");
        } else {
            var record = contractors.check(p.company(), p.person());
            var certs = cert == null || "LEADER".equals(p.role()) ? Set.<String>of() : Set.of(cert);
            check(
                    admitted(
                            record.admitted()
                                    && !record.blocked()
                                    && record.insured()
                                    && admission.eligible(p.person(), p.company(), f.location),
                            entry.enteredOn(p.person(), date),
                            entry.isInside(p.person()),
                            entry.canWork(p.person(), f.location, certs)),
                    "人员准入、证训、当日入厂或在场依据无效");
        }
    }

    public void people(PermitFile f) {
        for (var member : f.roster) person(f, member);
        for (var part : f.parts)
            for (var role : f.policy.roles().getOrDefault(part.type(), List.of()))
                check(f.roster.stream().anyMatch(v -> role.equals(v.role())), "缺少专项人员 " + role);
        if (!f.plan.gases().isEmpty())
            check(f.roster.stream().anyMatch(v -> "TESTER".equals(v.role())), "缺少检测人");
        for (var person : members(f)) {
            check(
                    f.roster.stream()
                                    .filter(v -> person.equals(v.person()))
                                    .map(PermitPerson::company)
                                    .distinct()
                                    .count()
                            == 1,
                    "人员归属不一致");
            var id = proof(f, person, "PERSON:" + f.id).facts();
            check(
                    id.path("present").asBoolean(false) && id.path("qualified").asBoolean(false),
                    "本人、专项证书或到场依据缺失");
        }
    }

    public void project(PermitFile f, boolean completed) {
        var p = f.plan;
        if (p.project() != null) {
            var src = project.getIfUnique();
            var action =
                    p.works().stream()
                            .filter(v -> "OPEN".equals(v.type()))
                            .map(PermitWork::grade)
                            .findFirst()
                            .orElse("");
            check(
                    src != null
                            && src.available(
                                    p.project(),
                                    p.order(),
                                    f.location,
                                    p.blind(),
                                    action,
                                    completed)
                            && done(f, "project", null)
                            && done(f, "territory", null),
                    "项目开工双确认或盲板原件未核实");
        }
    }

    public List<PermitLink> links(PermitFile f, boolean active) {
        var list = new ArrayList<PermitLink>();
        for (var id : f.plan.documents()) {
            var doc = energy.original(id);
            check(
                    doc.equipment.equals(f.equipment)
                            && doc.location.equals(f.location)
                            && (doc.plan.order().equals(f.plan.order())
                                    || proof(f, id, "SHARE:" + f.plan.order())
                                            .facts()
                                            .path("approved")
                                            .asBoolean(false)),
                    "专业单据或共用关系不符");
            if (active)
                check(
                        "IN_FORCE".equals(doc.status) && doc.plan.due().isAfter(s.now()),
                        "关联单未生效或已到期");
            for (var point : f.plan.points())
                if (id.equals(point.document())) {
                    check(
                            point.kind().equals(doc.plan.kind())
                                    && doc.plan.point().equals(point.point())
                                    && doc.plan.circuit().equals(point.circuit()),
                            "设备、点位、回路或联系单不匹配");
                }
            list.add(new PermitLink(id, doc.number, doc.plan.kind(), doc.status, doc.plan.due()));
        }
        return list;
    }

    public Set<String> requiredMeasures(PermitFile f) {
        var items = new LinkedHashSet<String>();
        for (var p : f.parts) for (var name : p.measures()) items.add(p.type() + "/" + name);
        for (var risk : f.plan.jha()) items.add("JHA/" + risk.control());
        return items;
    }

    public void scope(PermitFile f, WorkSite work) {
        var p = f.plan;
        check(
                f.installation.equals(
                                occurrences
                                        .require(f.equipment, f.location, s.time(s.now()))
                                        .installationId())
                        && f.installation.equals(work.installation())
                        && work.equipment().equals(f.equipment)
                        && f.location.equals(work.location())
                        && f.owner.equals(work.owner())
                        && s.policy().equals(f.policy),
                "工单、装置或适用规则已变更，请重新核准");
        var basis = proof(f, p.order(), "WORK_SCOPE");
        var facts = basis.facts();
        check(f.basis == null || basis.id().equals(f.basis), "范围核准版本变化，请重办");
        check(
                facts.path("required").isArray()
                        && facts.path("upgrade").isBoolean()
                        && facts.path("approved").asBoolean(false)
                        && p.scope().equals(facts.path("scope").asText())
                        && work.installation()
                                .toString()
                                .equals(facts.path("installation").asText()),
                "属地未核定作业类型、范围或管理升级");
        var required = new HashSet<>(work.required());
        facts.path("required").forEach(v -> required.add(v.asText()));
        check(
                f.parts.stream().map(Part::type).toList().containsAll(required)
                        && f.parts.equals(
                                classify(
                                        p,
                                        f.policy,
                                        facts.path("upgrade").asBoolean()
                                                ? facts.path("hotTier").asText()
                                                : null)),
                "漏选作业或未按要求升级");
        if (has(f, "HOT"))
            check(
                    facts.path("calendarChecked").asBoolean(false)
                            && facts.path("nightChecked").asBoolean(false),
                    "请核对节假日、公休日和夜间升级要求");
        if (has(f, "HOT") && facts.path("upgrade").asBoolean())
            check(
                    f.parts.stream()
                            .anyMatch(
                                    v ->
                                            "HOT".equals(v.type())
                                                    && v.grade()
                                                            .equals(
                                                                    facts.path("hotGrade")
                                                                            .asText())),
                    "升级管理须与核准的动火等级相符");
        if ("URGENT".equals(p.urgency())) check(facts.path("urgent").asBoolean(false), "抢修未核准");
        var review = proof(f, f.id, "PLAN").facts();
        check(
                review.path("plan").isObject()
                        && s.plan(review.path("plan")).equals(p)
                        && review.path("safe").asBoolean(false)
                        && review.path("independent").asBoolean(false)
                        && review.path("drill").asBoolean(false)
                        && review.path("activation").asBoolean(false)
                        && review.path("system").asText().equals(p.mode())
                        && review.path("digital").isBoolean()
                        && (!review.path("digital").asBoolean()
                                || review.path("integrationsVerified").asBoolean(false)),
                "方案、独立复核、演练、启用或正式签批系统依据不足");
        check(
                !facts.path("project").isTextual()
                        || facts.path("project").asText().equals(String.valueOf(p.project())),
                "缺少关联项目");
        check(
                review.path("recipients").isArray() && review.path("recipients").size() > 0,
                "未核定属地、监护和安全岗通知对象");
        var recipients = new LinkedHashSet<UUID>();
        review.path("recipients").forEach(v -> recipients.add(UUID.fromString(v.asText())));
        check(users.activeAccountIds(recipients).containsAll(recipients), "通知对象已失效");
        f.recipients = List.copyOf(recipients);
        f.coordinator = UUID.fromString(review.path("coordinator").asText());
        f.basis = basis.id();
        check(users.user(f.coordinator).filter(UserRef::active).isPresent(), "缺少属地协调人");
        if (!"INTERNAL".equals(p.mode())) return;
        if (blind(p)) check(review.path("blind").asText().equals(p.blind().toString()), "盲板与位置图不符");
        check(review.path("radiationComplete").asBoolean(false), "须核对整个作业区域的放射源，不得以可见清单为空推定安全");
        if (has(f, "HEIGHT")) {
            var height =
                    p.works().stream()
                            .filter(v -> "HEIGHT".equals(v.type()))
                            .findFirst()
                            .orElseThrow();
            check(
                    height.grade().equals(review.path("heightGrade").asText())
                            && height.fields()
                                    .get("危险因素")
                                    .equals(review.path("heightHazards").asText())
                            && height.fields().get("高度").equals(review.path("height").asText()),
                    "高度及客观危险因素未按核准标准判级");
        }
        check(
                review.path("critical").isArray() && review.path("documents").isArray(),
                "缺少关键措施或专业单据适用清单");
        var critical = new HashSet<String>();
        review.path("critical").forEach(v -> critical.add(v.asText()));
        var measures = requiredMeasures(f);
        check(measures.containsAll(critical), "漏办关键措施");
        for (var v : measures)
            check(
                    measure(
                            p.choices().get(v),
                            critical.contains(v) || v.startsWith("JHA/"),
                            p.reasons().get(v)),
                    "措施未选择或关键项不得免除 " + v);
        var docs = links(f, false).stream().map(PermitLink::kind).toList();
        review.path("documents").forEach(v -> check(docs.contains(v.asText()), "漏关联专业单据"));
        check(!has(f, "TEMP") || docs.contains("TEMP"), "临电必须关联申请");
        for (var point : p.points())
            if (point.document() != null)
                check(p.documents().contains(point.document()), "漏关联隔离点原件");
        validateGas(f, review);
    }

    private void validateGas(PermitFile f, JsonNode review) {
        var r = f.policy;
        check(review.path("gasApproved").asBoolean(false), "气检方案或免检依据待核实");
        if (!f.plan.gases().isEmpty()) {
            check(
                    review.path("requiredSamples").isArray()
                            && !review.path("requiredSamples").isEmpty(),
                    "未核定介质和必测项目");
            for (var required : review.path("requiredSamples")) {
                check(
                        f.plan.gases().stream()
                                .anyMatch(
                                        g ->
                                                g.type().equals(required.path("type").asText())
                                                        && g.point()
                                                                .equals(
                                                                        required.path("point")
                                                                                .asText())
                                                        && g.medium()
                                                                .equals(
                                                                        required.path("medium")
                                                                                .asText())
                                                        && g.item()
                                                                .equals(
                                                                        required.path("item")
                                                                                .asText())
                                                        && g.unit()
                                                                .equals(
                                                                        required.path("unit")
                                                                                .asText())
                                                        && required.path("high").isNumber()
                                                        && g.high() != null
                                                        && g.high()
                                                                        .compareTo(
                                                                                required.path(
                                                                                                "high")
                                                                                        .decimalValue())
                                                                <= 0
                                                        && (!required.path("low").isNumber()
                                                                || g.low() != null
                                                                        && g.low()
                                                                                        .compareTo(
                                                                                                required.path(
                                                                                                                "low")
                                                                                                        .decimalValue())
                                                                                >= 0)),
                        "缺少逐点必测项目或限值过宽");
            }
        } else
            check(
                    review.path("noGasRequired").asBoolean(false)
                            && review.path("requiredSamples").isArray()
                            && review.path("requiredSamples").isEmpty(),
                    "无检测方案时必须另核免检依据");
        for (var part : f.parts) {
            var gases = f.plan.gases().stream().filter(g -> part.type().equals(g.type())).toList();
            var items = gases.stream().map(GasPlan::item).toList();
            boolean space = "SPACE".equals(part.type()), hot = "HOT".equals(part.type());
            check(!(space || hot) || items.contains("FUEL"), "缺少可燃气体检测");
            check(!space || items.contains("O2"), "受限空间缺氧气检测");
            if (space || hot && "SPECIAL".equals(part.grade()))
                check(review.path("continuous").asBoolean(false), "缺少连续监测依据");
            if (hot) {
                var system =
                        f.plan.works().stream()
                                .filter(w -> "HOT".equals(w.type()))
                                .findFirst()
                                .orElseThrow()
                                .fields()
                                .get("系统");
                check(Set.of("系统内", "系统外", "外壁").contains(system), "请选择系统内、系统外或外壁");
                if ("外壁".equals(system))
                    check(
                            gases.stream().map(GasPlan::point).distinct().count()
                                            >= INSIDE_AND_OUTSIDE_POINTS
                                    && review.path("insideAndOutside").asBoolean(false),
                            "请分别核对设备内部和动火点周围测点");
            }
            for (var g : gases) {
                check(
                        filled(g.point())
                                && filled(g.medium())
                                && filled(g.item())
                                && filled(g.unit())
                                && g.high() != null
                                && g.minutes() > 0
                                && (!(space || hot || review.path("digital").asBoolean())
                                        || g.minutes() <= r.minutes())
                                && (g.interval() == null || g.interval() > 0)
                                && (!space
                                        || g.interval() != null
                                                && g.interval() <= r.recordMinutes()),
                        "检测点、单位、上下限或频次不符合要求");
                if ("FUEL".equals(g.item())) {
                    var lel = review.path("lel").path(g.medium());
                    check(
                            lel.isNumber()
                                    && lel.decimalValue().signum() > 0
                                    && "VOL%".equals(g.unit()),
                            "缺少爆炸下限，禁止直接比较不同单位");
                    check(
                            g.high()
                                            .compareTo(
                                                    r.fuel()
                                                            .get(
                                                                    lel.decimalValue()
                                                                                            .compareTo(
                                                                                                    r.fuel()
                                                                                                            .getFirst())
                                                                                    >= 0
                                                                            ? 1
                                                                            : 2))
                                    <= 0,
                            "可燃气体标准不得放宽");
                } else if ("O2".equals(g.item()))
                    check(
                            "VOL%".equals(g.unit())
                                    && g.low() != null
                                    && g.low().compareTo(r.oxygen().getFirst()) >= 0
                                    && g.high()
                                                    .compareTo(
                                                            r.oxygen()
                                                                    .get(
                                                                            review.path("enriched")
                                                                                            .asBoolean(
                                                                                                    false)
                                                                                    ? 2
                                                                                    : 1))
                                            <= 0,
                            "氧气标准不得放宽");
            }
        }
        check(f.plan.gases().stream().allMatch(g -> has(f, g.type())), "检测与分项不一致");
    }

    public PermitReading read(PermitFile f, PermitSample v, CurrentUser u) {
        check(
                v != null
                        && v.index() >= 0
                        && v.index() < f.plan.gases().size()
                        && v.meter() != null
                        && v.taken() != null
                        && !v.taken().isAfter(s.now())
                        && !v.taken().isBefore(f.created)
                        && v.reading() != null
                        && filled(v.unit()),
                "检测输入不完整");
        var meter = meters.check(v.meter(), day(v.taken()));
        var valid =
                meter.valid()
                        && meter.certificateVersion() != null
                        && meters.check(v.meter(), day(s.now())).valid();
        var plan = f.plan.gases().get(v.index());
        var previous = latest(f, v.index());
        return new PermitReading(
                v,
                meter.certificateVersion(),
                u.personId(),
                s.now(),
                within(plan, v.reading(), v.unit(), valid)
                        && (previous == null || v.taken().isAfter(previous.sample().taken())));
    }

    public void gas(PermitFile f, boolean running) {
        for (int n = 0; n < f.plan.gases().size(); n++) {
            var g = f.plan.gases().get(n);
            var row = latest(f, n);
            check(row != null && row.valid(), "缺项、超限或检测仪无效");
            var sample = row.sample();
            var validity = meters.check(sample.meter(), day(s.now()));
            check(
                    validity.valid()
                            && row.certificate() != null
                            && row.certificate().equals(validity.certificateVersion()),
                    "检测仪已过期或换证");
            check(
                    day(sample.taken()).equals(day(s.now()))
                            && (running
                                    ? g.interval() == null
                                            || fresh(sample.taken(), s.now(), g.interval())
                                    : fresh(sample.taken(), s.now(), g.minutes())),
                    "取样已超时，须重新检测");
            if (f.paused != null && !running) {
                int minutes =
                        f.parts.stream()
                                .map(
                                        v ->
                                                f.policy
                                                        .retest()
                                                        .getOrDefault(
                                                                v.type() + "." + v.grade(),
                                                                f.policy.retest().get(v.type())))
                                .filter(Objects::nonNull)
                                .min(Integer::compareTo)
                                .orElse(0);
                if (!fresh(f.paused, s.now(), minutes)
                        || f.readings.stream()
                                .anyMatch(v -> !v.valid() && !v.received().isBefore(f.paused)))
                    check(sample.taken().isAfter(f.paused), "本次中断须复测");
            }
            check(
                    done(f, "gas-watch", Integer.toString(n))
                            && done(f, "gas-review", Integer.toString(n))
                            && !last(f, "gas-watch", Integer.toString(n))
                                    .at()
                                    .isBefore(row.received())
                            && !last(f, "gas-review", Integer.toString(n))
                                    .at()
                                    .isBefore(last(f, "gas-watch", Integer.toString(n)).at()),
                    "本次读数尚未核对复查");
        }
    }

    public void ready(PermitFile f, WorkSite work, boolean running) {
        scope(f, work);
        people(f);
        machines(f, true);
        project(f, false);
        check(
                near(f).equals(f.radiation)
                        && protectedSite(
                                Set.copyOf(f.radiation),
                                f.radiation.stream()
                                        .filter(id -> done(f, "radiation", id.toString()))
                                        .collect(Collectors.toSet())),
                "放射源范围或防护需专业核定");
        for (var item : requiredMeasures(f)) check(done(f, "review-measure", item), "措施未逐项复核");
        var verified =
                f.plan.points().stream()
                        .filter(p -> done(f, "verify", p.point()))
                        .map(PermitPoint::point)
                        .collect(Collectors.toSet());
        check(
                isolated(
                        f.plan.points().stream()
                                .map(PermitPoint::point)
                                .collect(Collectors.toSet()),
                        verified,
                        links(f, true).size() == f.plan.documents().size()),
                "隔离或专业联系单未全部核实");
        if (!f.plan.points().isEmpty())
            check(filled(f.plan.box()) && locks(f).containsAll(members(f)), "个人锁或集体锁箱未核实");
        gas(f, running);
        if (!s.compatible(f))
            check(
                    proof(f, f.id, "COORDINATION").facts().path("compatible").asBoolean(false),
                    "存在交叉作业，禁止同时开展");
        for (var log : f.history)
            if (log.signature() != null)
                check(signing.verified(log.signature(), log.actor(), log.field()), "签名原文或效力已变化");
    }

    public boolean externalRecovery(EnergyFile contact, boolean actual) {
        return site.read(contact.equipment, contact.location, contact.id, "EXTERNAL_RECOVERY")
                .map(v -> v.facts())
                .filter(
                        v ->
                                v.path("allReturned").asBoolean(false)
                                        && v.path("allClosed").asBoolean(false)
                                        && v.path("authorized").asBoolean(false)
                                        && v.path("verified").asBoolean(false)
                                        && contact.plan.circuit().equals(v.path("circuit").asText())
                                        && contact.plan.point().equals(v.path("point").asText())
                                        && (!actual || v.path("allReleased").asBoolean(false)))
                .isPresent();
    }
}
