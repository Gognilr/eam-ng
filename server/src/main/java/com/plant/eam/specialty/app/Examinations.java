package com.plant.eam.specialty.app;

import static com.plant.eam.specialty.app.ComplianceStore.*;
import static com.plant.eam.specialty.domain.ComplianceRules.*;

import com.plant.eam.asset.api.*;
import com.plant.eam.audit.api.*;
import com.plant.eam.authz.api.*;
import com.plant.eam.common.*;
import com.plant.eam.common.security.*;
import com.plant.eam.config.api.*;
import com.plant.eam.file.api.*;
import com.plant.eam.iam.api.*;
import com.plant.eam.inspection.api.AnnualCheckApi;
import com.plant.eam.maint.api.ComplianceOrderApi;
import com.plant.eam.org.api.*;
import com.plant.eam.specialty.api.*;
import com.plant.eam.specialty.api.Compliance.*;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

@Service
@Transactional
@NoDataScope(reason = "原件按组织、专业、域及实物复核，后台限已绑定来源")
public class Examinations {
    private final EquipmentBusinessWriteApi events;
    private final InspectionEvidence source;
    private final ComplianceStore store;
    private final CompliancePlans plans;
    private final JdbcTemplate db;
    private final AssetReferenceLockApi assets;
    private final InspectionRegisterApi register;
    private final AnnualCheckApi annualChecks;
    private final ComplianceOrderApi corrective;
    private final DataScopeChecker access;
    private final FileBusinessReferenceApi files;
    private final FileApi fileApi;
    private final ObjectMapper json;
    private final Ids ids;
    private final ParamApi params;
    private final MobileIdentityApi mobile;

    public Examinations(
            EquipmentBusinessWriteApi events,
            InspectionEvidence source,
            ComplianceStore store,
            CompliancePlans plans,
            JdbcTemplate db,
            AssetReferenceLockApi assets,
            InspectionRegisterApi register,
            AnnualCheckApi annualChecks,
            ComplianceOrderApi corrective,
            DataScopeChecker access,
            FileBusinessReferenceApi files,
            FileApi fileApi,
            ObjectMapper json,
            Ids ids,
            ParamApi params,
            MobileIdentityApi mobile) {
        this.events = events;
        this.source = source;
        this.store = store;
        this.plans = plans;
        this.db = db;
        this.assets = assets;
        this.register = register;
        this.annualChecks = annualChecks;
        this.corrective = corrective;
        this.access = access;
        this.files = files;
        this.fileApi = fileApi;
        this.json = json;
        this.ids = ids;
        this.params = params;
        this.mobile = mobile;
    }

    private EquipmentRef lock(ComplianceTask t) {
        var e = assets.lockEquipment(t.equipment());
        if (!e.classId().equals(t.classification())
                || !t.owner().equals(e.ownerOrgId())
                || !t.specialty().equals(e.specialtyCode())
                || !t.domain().equals(e.domainCode())) throw missing();
        expect(active(e.useStatus()));
        return e;
    }

    private void update(
            ComplianceTask t,
            String status,
            String send,
            String agency,
            UUID check,
            UUID order,
            LocalDate done,
            UUID actor) {
        expect(
                db.update(
                                """
            update specialty.compliance_task set status=?,send_status=?,agency=?,check_id=?,work_order_id=?,
            started_at=coalesce(started_at,?),completed_on=?,on_time=?,updated_at=?,updated_by=?,version=version+1
            where id=? and version=?
            """,
                                status,
                                send,
                                agency,
                                check,
                                order,
                                store.now(),
                                done,
                                done == null ? null : !done.isAfter(t.due()),
                                store.now(),
                                actor,
                                t.id(),
                                t.version())
                        == 1);
    }

    private UUID evidence(ComplianceTask t, String action, ComplianceCommand c, UUID actor) {
        return db.queryForObject(
                """
            insert into specialty.result_version(created_at,created_by,task_id,revision,action,conclusion,inspected_on,
            valid_until,report_no,file_id,label_code,payload) values(?,?,?,?,?,?,?,?,?,?,?,cast(? as jsonb))
            returning id
            """,
                UUID.class,
                store.now(),
                actor,
                t.id(),
                t.version() + 1,
                action,
                c.conclusion(),
                c.date(),
                c.nextDue(),
                c.reportNo(),
                c.fileId(),
                c.label(),
                json.writeValueAsString(c));
    }

    public TaskHistory act(UUID id, String action, ComplianceCommand c) {
        var u = store.web("compliance:execute");
        var name = action + "/" + id;
        var prior = store.replay(c.operation(), name, c);
        var t = store.task(id, true);
        var d = t.definition();
        if (meter(d) && !store.has(u.id(), "meter:edit")
                || "issue".equals(action) && !store.has(u.id(), "se:manage")) throw denied();
        if (prior != null) {
            expect(id.equals(prior));
            return store.detail(id);
        }
        var e = lock(t);
        expect(t.version() == c.version() && t.availableActions().contains(action));
        switch (action) {
            case "start", "send", "issue", "recheck" -> {
                if (t.order() != null) {
                    access.requireRead("WO", t.order());
                    expect(corrective.closed(id, t.order(), e.id()));
                }
                if (d.outsourced() || "send".equals(action)) require(text(c.agency()));
                UUID check = t.annual();
                if ("issue".equals(action)) {
                    require(c.template() != null && c.date() != null);
                    check =
                            annualChecks.issueFor(
                                    id,
                                    e.id(),
                                    c.template(),
                                    e.classId(),
                                    d.responsible(),
                                    c.date().plusDays(1).atStartOfDay(ZONE).toOffsetDateTime(),
                                    c.operation());
                }
                if ("recheck".equals(action)) {
                    require(text(c.findings()));
                    if (t.order() == null)
                        require(c.foundAt() != null && !c.foundAt().isAfter(store.now()));
                }
                update(
                        t,
                        meter(d) && "PRE_USE".equals(d.meter().method())
                                ? "PLANNED"
                                : "IN_PROGRESS",
                        "send".equals(action) ? shipping(t.sendStatus(), action) : t.sendStatus(),
                        c.agency(),
                        check,
                        t.order(),
                        null,
                        u.id());
            }
            case "order" -> {
                require(
                        text(c.findings())
                                && text(c.orderType())
                                && c.foundAt() != null
                                && !c.foundAt().isAfter(store.now())
                                && e.locationId() != null);
                var order =
                        corrective.correction(
                                t.id(),
                                t.version(),
                                e.id(),
                                e.locationId(),
                                c.foundAt(),
                                c.findings(),
                                c.orderType());
                update(t, t.status(), t.sendStatus(), t.agency(), t.annual(), order, null, u.id());
            }
            case "pre-use" -> {
                require(
                        text(c.findings())
                                && c.date() != null
                                && !c.date().isAfter(store.today())
                                && ("PASS".equals(c.conclusion()) || "FAIL".equals(c.conclusion()))
                                && c.nextDue() == null
                                && c.fileId() == null
                                && c.label() == null);
                evidence(t, action, c, u.id());
                update(
                        t,
                        "PASS".equals(c.conclusion()) ? "PLANNED" : "RECTIFY",
                        null,
                        null,
                        null,
                        t.order(),
                        null,
                        u.id());
            }
            case "close" ->
                    update(
                            t,
                            t.status(),
                            shipping(t.sendStatus(), action),
                            t.agency(),
                            t.annual(),
                            t.order(),
                            t.completed(),
                            u.id());
            case "return", "complete" -> {
                complete(t, e, c, u.id(), action);
            }
            default -> throw conflict();
        }
        if (!Set.of("return", "complete", "pre-use").contains(action)) {
            require(c.fileId() == null && c.conclusion() == null && c.label() == null);
            evidence(t, action, c, u.id());
        }
        store.save(c.operation(), id, name, c);
        expect(u.equals(store.actor()));
        return store.detail(id);
    }

    public List<TaskHistory> issue(CheckBatch batch) {
        var result = new ArrayList<TaskHistory>();
        UUID kind = null;
        for (var id : new TreeSet<>(batch.tasks().keySet())) {
            var key =
                    UUID.nameUUIDFromBytes(
                            (batch.operation() + "/" + id)
                                    .getBytes(java.nio.charset.StandardCharsets.UTF_8));
            var item =
                    act(
                            id,
                            "issue",
                            new ComplianceCommand(
                                    key,
                                    batch.tasks().get(id),
                                    null,
                                    batch.template(),
                                    batch.due(),
                                    null,
                                    null,
                                    null,
                                    null,
                                    null,
                                    null,
                                    null,
                                    null,
                                    null,
                                    null));
            if (kind == null) kind = item.task().classification();
            require(kind.equals(item.task().classification()));
            result.add(item);
        }
        return result;
    }

    private void complete(
            ComplianceTask t, EquipmentRef e, ComplianceCommand c, UUID actor, String action) {
        var d = t.definition();
        require(c.date() != null && !c.date().isAfter(store.today()) && text(c.conclusion()));
        if (annual(d)) {
            boolean recheck =
                    store.detail(t.id()).versions().stream()
                            .anyMatch(v -> "recheck".equals(v.action()));
            expect(
                    annualChecks.accepted(
                            t.annual(), t.id(), e.id(), "PASS".equals(c.conclusion()) && !recheck));
        }
        boolean pre = meter(d) && "PRE_USE".equals(d.meter().method());
        if (meter(d) && !pre) {
            require(
                    Set.of("QUALIFIED", "DOWNGRADED", "SCRAPPED").contains(c.conclusion())
                            && text(c.label()));
            require(
                    qualified(c.conclusion(), c.label())
                            || "DOWNGRADED".equals(c.conclusion()) && "RESTRICTED".equals(c.label())
                            || "SCRAPPED".equals(c.conclusion()) && "PROHIBITED".equals(c.label()));
            require(
                    "SCRAPPED".equals(c.conclusion())
                            || c.nextDue() != null
                            || "ONCE".equals(d.meter().method()));
        } else {
            require(
                    Set.of("PASS", "FAIL", "CONDITIONAL").contains(c.conclusion())
                            && c.label() == null);
        }
        if (!annual(d) && !pre) require(c.fileId() != null && text(c.reportNo()));
        if (!store.detail(t.id()).versions().stream()
                .filter(entry -> Set.of("complete", "return").contains(entry.action()))
                .allMatch(entry -> !c.date().isBefore(entry.data().date()))) throw conflict();
        if (c.fileId() != null) {
            files.bind(c.fileId(), store.docType(), t.id());
            expect(
                    fileApi.forDocument(store.docType(), t.id()).stream()
                            .anyMatch(
                                    f ->
                                            f.id().equals(c.fileId())
                                                    && "COMPLIANCE_REPORT".equals(f.category())));
        }
        var v = c.measurements();
        if ("SV_CALIBRATION".equals(d.kind())) {
            require(
                    v != null
                            && v.setPressure() != null
                            && v.openingPressure() != null
                            && v.reseatPressure() != null
                            && v.setPressure().signum() > 0
                            && v.openingPressure().signum() > 0
                            && v.reseatPressure().signum() >= 0
                            && text(v.sealNo())
                            && text(v.sealTest())
                            && Set.of("PASS", "FAIL").contains(v.sealTest()));
            require(!"FAIL".equals(v.sealTest()) || !"PASS".equals(c.conclusion()));
        }
        if ("INST_CALIBRATION".equals(d.kind())) {
            require(v != null && v.points() != null && !v.points().isEmpty());
            if ("PASS".equals(c.conclusion()))
                require(
                        v.points().stream()
                                .allMatch(
                                        p ->
                                                p.after()
                                                                .subtract(p.standard())
                                                                .abs()
                                                                .compareTo(p.tolerance())
                                                        <= 0));
        }
        var status = decision(c.conclusion());
        boolean passed = "DONE".equals(status);
        if (!passed) require(text(c.findings()));
        boolean retired = "SCRAPPED".equals(c.conclusion());
        boolean once = meter(d) && "ONCE".equals(d.meter().method());
        if (once) require(c.nextDue() == null);
        var next = retired || once ? null : next(c.date(), c.nextDue(), d.months());
        if (pre) require(c.nextDue() == null);
        if (retired) require(c.nextDue() == null);
        if (passed && !retired && !pre && (!meter(d) || !"ONCE".equals(d.meter().method())))
            require(next != null);
        if (next != null) require(next.isAfter(c.date()) && !next.equals(t.due()));
        boolean publish = periodic(d) && passed;
        if (publish) require(text(t.agency()) && text(c.grade()));
        var revision =
                publish
                        ? db.queryForObject(
                                "select registration_version from specialty.compliance_item where id=?",
                                Integer.class,
                                t.item())
                        : 0;
        if (publish)
            register.record(
                    new InspectionRegisterApi.Outcome(
                            t.id(),
                            e.id(),
                            t.registration(),
                            revision,
                            c.date(),
                            t.agency(),
                            c.conclusion(),
                            c.grade(),
                            next,
                            c.reportNo(),
                            publish));
        var proof = evidence(t, action, c, actor);
        update(
                t,
                status,
                "return".equals(action) ? shipping(t.sendStatus(), action) : null,
                t.agency(),
                t.annual(),
                passed ? t.order() : null,
                passed ? c.date() : null,
                actor);
        events.recordEvent(source.event(t.id(), t.equipment(), proof, c));
        if (passed) plans.advance(t, c.date(), next, actor, publish);
    }

    public CurrentUser terminal() {
        var u = store.actor();
        if (u.deviceId() == null
                || !store.has(u.id(), "compliance:execute")
                || !Set.of("EX_PAD", "EX_PHONE").contains(u.deviceKind())) throw denied();
        var t = mobile.currentTerminal();
        if (!u.deviceId().equals(t.deviceId())
                || !"ACTIVE".equals(t.status())
                || !t.deviceKind().equals(u.deviceKind())
                || !t.mode().equals(u.deviceMode())
                || !Set.of("QR_PIN", "CARD_PIN", "PASSWORD").contains(u.loginType())
                || !("SHARED".equals(t.mode()) && t.ownerOrgId() != null
                        || "PERSONAL".equals(t.mode())
                                && "EX_PHONE".equals(t.deviceKind())
                                && u.id().equals(t.ownerUserId()))) throw denied();
        return u;
    }

    private boolean assigned(ComplianceTask t, CurrentUser u) {
        return !t.definition().outsourced()
                && !annual(t.definition())
                && t.definition().responsible().equals(u.orgUnitId())
                && (!meter(t.definition())
                        || "PRE_USE".equals(t.definition().meter().method())
                                && store.has(u.id(), "meter:edit"));
    }

    public FieldWindow window() {
        var u = terminal();
        var until = store.today().plusDays(params.requiredInteger("specialty.window-days"));
        return new FieldWindow(
                u.id(),
                u.deviceId(),
                store.list(null, null, false).stream()
                        .filter(
                                t ->
                                        assigned(t, u)
                                                && !t.due().isAfter(until)
                                                && !t.availableActions().isEmpty()
                                                && Set.of("PLANNED", "IN_PROGRESS")
                                                        .contains(t.status()))
                        .toList());
    }

    public ComplianceTask field(UUID id, FieldReading input) {
        var u = terminal();
        if (!u.id().equals(input.actor()) || !u.deviceId().equals(input.device())) throw denied();
        var prior = store.replay(input.operation(), "field/" + id, input);
        var t = store.task(id, true);
        if (!assigned(t, u) || !input.code().equals(t.code())) throw missing();
        if (prior != null) {
            expect(id.equals(prior));
            return t;
        }
        var e = lock(t);
        expect(
                t.version() == input.version()
                        && Set.of("PLANNED", "IN_PROGRESS").contains(t.status())
                        && !t.due()
                                .isAfter(
                                        store.today()
                                                .plusDays(
                                                        params.requiredInteger(
                                                                "specialty.window-days"))));
        require(
                input.code().equals(e.equipCode())
                        && !input.observed().isAfter(store.now())
                        && Set.of("PASS", "FAIL").contains(input.result()));
        var c =
                new ComplianceCommand(
                        input.operation(),
                        t.version(),
                        null,
                        null,
                        input.observed().atZoneSameInstant(ZONE).toLocalDate(),
                        input.result(),
                        null,
                        null,
                        null,
                        null,
                        input.observation(),
                        null,
                        null,
                        null,
                        input.observed());
        if (meter(t.definition()) && "FAIL".equals(input.result())) {
            evidence(t, "reading", c, u.id());
            update(t, "RECTIFY", null, t.agency(), null, t.order(), null, u.id());
        } else {
            evidence(t, "reading", c, u.id());
            update(
                    t,
                    meter(t.definition()) ? "PLANNED" : "IN_PROGRESS",
                    null,
                    t.agency(),
                    null,
                    t.order(),
                    null,
                    u.id());
        }
        store.save(input.operation(), id, "field/" + id, input);
        return store.task(id, false);
    }
}
