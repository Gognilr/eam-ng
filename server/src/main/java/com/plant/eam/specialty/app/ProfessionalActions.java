package com.plant.eam.specialty.app;

import static com.plant.eam.specialty.app.ComplianceStore.*;
import static com.plant.eam.specialty.domain.ProfessionalRules.*;

import com.plant.eam.approval.api.*;
import com.plant.eam.asset.api.*;
import com.plant.eam.audit.api.*;
import com.plant.eam.authz.api.*;
import com.plant.eam.common.*;
import com.plant.eam.common.security.*;
import com.plant.eam.config.api.*;
import com.plant.eam.file.api.*;
import com.plant.eam.iam.api.*;
import com.plant.eam.lifecycle.api.*;
import com.plant.eam.maint.api.ComplianceOrderApi;
import com.plant.eam.notify.api.*;
import com.plant.eam.org.api.*;
import com.plant.eam.rule.api.*;
import com.plant.eam.specialty.api.*;
import com.plant.eam.specialty.api.ProfessionalModel.*;
import com.plant.eam.specialty.spi.*;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import tools.jackson.databind.*;

@Service
@Transactional
@NoDataScope(reason = "按当前任职和动作权限逐件核对原件范围，系统回执仅按绑定来源和持久化版本办理")
public class ProfessionalActions {
    private static final int CODE_LENGTH = 80;

    private final ProfessionalStore s;
    private final ComplianceStore store;
    private final ProfessionalBoard board;
    private final JointInspection joints;
    private final ProfessionalMeasurements measurements;
    private final SettingActions settings;
    private final Examinations exams;
    private final AssetReferenceLockApi assets;
    private final EquipmentOccurrenceApi occurrences;
    private final EquipmentBusinessWriteApi ledger;
    private final ProfessionalHistory history;
    private final ComplianceOrderApi corrective;
    private final FileBusinessReferenceApi files;
    private final FileApi fileApi;
    private final Ids ids;
    private final DataScopeChecker scope;
    private final OrgQueryApi org;
    private final ParamApi params;
    private final ComplianceQueries queries;

    public ProfessionalActions(
            ProfessionalStore s,
            ComplianceStore store,
            ProfessionalBoard board,
            JointInspection joints,
            ProfessionalMeasurements measurements,
            SettingActions settings,
            Examinations exams,
            AssetReferenceLockApi assets,
            EquipmentOccurrenceApi occurrences,
            EquipmentBusinessWriteApi ledger,
            ProfessionalHistory history,
            ComplianceOrderApi corrective,
            FileBusinessReferenceApi files,
            FileApi fileApi,
            Ids ids,
            DataScopeChecker scope,
            OrgQueryApi org,
            ParamApi params,
            ComplianceQueries queries) {
        this.s = s;
        this.store = store;
        this.board = board;
        this.joints = joints;
        this.measurements = measurements;
        this.settings = settings;
        this.exams = exams;
        this.assets = assets;
        this.occurrences = occurrences;
        this.ledger = ledger;
        this.history = history;
        this.corrective = corrective;
        this.files = files;
        this.fileApi = fileApi;
        this.ids = ids;
        this.scope = scope;
        this.org = org;
        this.params = params;
        this.queries = queries;
    }

    private static final Set<String> FIELD =
            Set.of("record", "recheck", "weld", "repair", "battery", "heat");

    public SpecDetail create(SpecCreate c) {
        var actor = store.web("compliance:edit");
        require(c != null && c.operation() != null && c.plan() != null);
        var p = s.copy(c.plan());
        require(text(p.kind));
        if (!board.registration().contains(p.kind)) throw denied();
        var prior = store.replay(c.operation(), "professional/create", c);
        if (prior != null) return board.detail(prior);
        require(
                p.equipment != null
                        && p.responsible != null
                        && text(p.code)
                        && p.code.length() <= CODE_LENGTH
                        && p.code.equals(p.code.strip())
                        && text(p.part)
                        && text(p.basis)
                        && "ACTIVE".equals(org.unit(p.responsible).status()));
        var e = assets.lockEquipment(p.equipment);
        require(
                e.locationId() != null
                        && e.classId() != null
                        && e.ownerOrgId() != null
                        && text(e.specialtyCode())
                        && text(e.domainCode()));
        var f = new SpecFile();
        f.id = ids.newId();
        f.plan = p;
        f.created = store.now();
        f.creator = actor.id();
        f.owner = e.ownerOrgId();
        f.location = e.locationId();
        f.specialty = e.specialtyCode();
        f.domain = e.domainCode();
        f.criticality = e.criticality();
        f.unit = e.unitId();
        f.equipmentCode = e.equipCode();
        f.equipmentName = e.name();
        if (p.classification != null) require(e.classId().equals(p.classification));
        p.classification = e.classId();
        f.installation = occurrences.require(e.id(), f.location, f.created).installationId();
        s.lock(f, null);
        boolean regular = !Set.of("WELD", "NDT", "RELAY").contains(p.kind);
        if (regular) require(p.due != null && p.months != null && p.months > 0);
        f.due = regular ? p.due : null;
        f.status = regular ? "PLANNED" : "REGISTERED";
        switch (p.kind) {
            case "ELEC", "LIGHTNING", "UPS" -> {
                if (p.kind.equals("LIGHTNING")) require(text(p.area));
                if (!text(p.agency) || !p.kind.equals("ELEC")) {
                    require(p.standards != null);
                    passed(p.standards, Collections.nCopies(p.standards.size(), BigDecimal.ZERO));
                }
            }
            case "INTERLOCK" -> {
                require(
                        text(p.grade)
                                && text(p.system)
                                && text(p.effect)
                                && text(p.logic)
                                && text(p.initial)
                                && p.sis != null
                                && p.required != null
                                && p.checklist != null
                                && !p.checklist.isEmpty()
                                && p.checklist.stream().allMatch(ComplianceStore::text)
                                && p.checklist.stream().distinct().count() == p.checklist.size()
                                && f.unit != null);
                require(!"SIS".equalsIgnoreCase(p.system) || p.sis);
                f.setting = p.initial;
            }
            case "RELAY" -> require(text(p.voltage) && !text(p.initial));
            case "TML" -> measurements.baseline(p);
            case "LDAR" ->
                    require(
                            text(p.component)
                                    && Set.of("VOC", "OTHER")
                                            .contains(Objects.toString(p.medium, ""))
                                    && Set.of("KEY", "GENERAL")
                                            .contains(Objects.toString(p.region, ""))
                                    && p.accessible != null
                                    && "ppm".equals(p.unit)
                                    && f.unit != null);
            case "RAD" -> {
                require(
                        text(p.isotope)
                                && text(p.maker)
                                && text(p.category)
                                && p.baseline != null
                                && !p.baseline.isAfter(store.today())
                                && p.activity != null
                                && p.activity.signum() > 0
                                && text(p.unit));
                f.registration =
                        queries.nearby(f.location).stream()
                                .filter(
                                        r ->
                                                p.code.equals(r.sourceNo())
                                                        && e.id().equals(r.equipment()))
                                .map(RadiationApi.RadSourceRef::id)
                                .findFirst()
                                .orElseThrow(ComplianceStore::missing);
                f.radiationStatus = "REGISTERED";
            }
            case "WELD" -> {
                require(
                        text(p.line)
                                && text(p.sequence)
                                && p.code.equals(p.line + "-" + p.sequence)
                                && text(p.material)
                                && text(p.size)
                                && text(p.method)
                                && p.heatRequired != null
                                && text(p.projectQualification));
                joints.weldingProject(p);
            }
            case "NDT" -> {}
            default -> throw conflict();
        }
        var input = new SpecInput();
        input.operation = c.operation();
        s.persist(f, "register", input, ids.newId(), actor);
        s.receipt(c.operation(), f.id, "professional/create", c);
        return board.detail(f.id);
    }

    private boolean assigned(SpecFile f, CurrentUser actor) {
        return !text(f.plan.agency)
                && actor.orgUnitId().equals(f.plan.responsible)
                && (f.due == null
                        || !f.due.isAfter(
                                store.today()
                                        .plusDays(params.requiredInteger("specialty.window-days")))
                        || !"PLANNED".equals(f.status));
    }

    public SpecWindow window() {
        var actor = exams.terminal();
        var jobs = new ArrayList<SpecJob>();
        for (var f : s.list()) {
            if (!assigned(f, actor)) continue;
            var actions = board.actions(f).stream().filter(FIELD::contains).toList();
            if (actions.isEmpty()) continue;
            var p = f.plan;
            jobs.add(
                    new SpecJob(
                            f.id,
                            f.version,
                            p.kind,
                            p.code,
                            f.equipmentCode,
                            p.part,
                            f.due,
                            p.unit,
                            p.method,
                            p.segment,
                            p.standards,
                            p.checklist,
                            actions,
                            f.last,
                            f.lastDate,
                            f.threshold,
                            f.firstDue,
                            f.finalDue,
                            f.result,
                            f.status));
        }
        return new SpecWindow(actor.id(), actor.deviceId(), jobs);
    }

    public SpecReceipt field(UUID id, String action, SpecInput c) {
        var actor = exams.terminal();
        if (c == null
                || !actor.id().equals(c.actor)
                || !actor.deviceId().equals(c.device)
                || !FIELD.contains(action)) throw denied();
        mutate(id, action, c, actor);
        return s.receipt(id, c.operation);
    }

    public SpecDetail act(UUID id, String action, SpecInput c) {
        var actor = store.web("compliance:view");
        mutate(id, action, c, actor);
        return board.detail(id);
    }

    public List<SpecReceipt> upload(List<SpecUpload> rows) {
        var actor = store.web("compliance:execute");
        require(rows != null && !rows.isEmpty());
        var receipts = new ArrayList<SpecReceipt>();
        for (var row : rows) {
            require(row != null && row.id() != null && row.input() != null);
            var f = s.get(row.id(), false);
            require(Set.of("LDAR", "TML").contains(f.plan.kind) && text(f.plan.agency));
            mutate(f.id, "record", row.input(), actor);
            receipts.add(s.receipt(f.id, row.input().operation));
        }
        return receipts;
    }

    private void mutate(UUID id, String action, SpecInput c, CurrentUser actor) {
        require(c != null && c.operation != null && c.version != null);
        var key = "professional/" + id + "/" + action;
        var prior = store.replay(c.operation, key, c);
        var f = s.get(id, true);
        var kind = f.plan.kind;
        if (actor.deviceId() != null
                && (!f.plan.code.equals(c.code)
                        || !actor.orgUnitId().equals(f.plan.responsible)
                        || text(f.plan.agency)
                        || !s.may(kind, false))) throw missing();
        if (prior != null) {
            expect(id.equals(prior));
            return;
        }
        expect(f.version == c.version && board.actions(f).contains(action));
        if (actor.deviceId() != null && !assigned(f, actor)) throw denied();
        require(c.observed != null);
        var e = s.lock(f, c.observed);
        f.criticality = e.criticality();
        measurements.checkSource(f);
        var day = c.observed.atZoneSameInstant(ZONE).toLocalDate();
        if (Set.of("record", "recheck", "repair", "report", "weld", "heat", "test", "close")
                .contains(action)) {
            expect(f.observed == null || !c.observed.isBefore(f.observed));
            if (Set.of("repair", "recheck", "report", "heat", "test", "close").contains(action)) {
                var latest =
                        s.entries(id, null).stream()
                                .filter(
                                        entry ->
                                                Set.of(
                                                                "repair", "report", "record",
                                                                "recheck", "heat", "test", "weld")
                                                        .contains(entry.action()))
                                .findFirst();
                if (latest.isPresent()) expect(!c.observed.isBefore(latest.get().input().observed));
            }
        }
        if (c.attachment != null) {
            files.bind(c.attachment, s.docType(), id);
            expect(
                    fileApi.forDocument(s.docType(), id).stream()
                            .anyMatch(
                                    r ->
                                            c.attachment.equals(r.id())
                                                    && "COMPLIANCE_REPORT".equals(r.category())));
        }
        var revision = ids.newId();
        if (Set.of("WELD", "NDT").contains(kind)) joints.act(f, action, c, day);
        else
            switch (action) {
                case "request-change",
                        "apply-change",
                        "withdraw-change",
                        "draft",
                        "submit",
                        "execute",
                        "verify" ->
                        settings.apply(f, action, c, actor);
                case "order" -> {
                    require(
                            text(f.finding)
                                    && f.found != null
                                    && text(c.orderType)
                                    && f.order == null);
                    f.order =
                            corrective.correction(
                                    id,
                                    f.version,
                                    e.id(),
                                    f.location,
                                    f.found,
                                    f.finding,
                                    c.orderType);
                    expect(f.order != null);
                }
                case "record", "recheck" -> {
                    if (f.order != null) {
                        scope.requireRead("WO", f.order);
                        expect(corrective.closed(f.id, f.order, e.id()));
                    }
                    measurements.measure(f, c, day, revision);
                }
                case "repair" -> {
                    require(text(c.note));
                    if ("LDAR".equals(kind) && f.firstRepair == null) f.firstRepair = day;
                    f.status = "RETEST";
                }
                case "delay" -> measurements.delay(f, c);
                case "rebase" -> measurements.rebase(f, c);
                case "battery" -> require(text(c.note) && text(c.point));
                case "license", "dose", "source-state" -> measurements.radiation(f, action, c, day);
                default -> throw conflict();
            }
        s.persist(f, action, c, revision, actor);
        if (Set.of("record", "recheck", "battery", "report").contains(action)) {
            ledger.recordEvent(history.event(f, revision, action, c));
            if (f.alert != null) s.notify(f, "specialty.tml.alert");
            if (revision.equals(f.leak)) s.notify(f, "specialty.ldar.leak-found");
        }
        s.receipt(c.operation, id, key, c);
    }
}
