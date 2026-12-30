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
import com.plant.eam.iam.api.*;
import com.plant.eam.lifecycle.api.*;
import com.plant.eam.notify.api.*;
import com.plant.eam.org.api.*;
import com.plant.eam.rule.api.*;
import com.plant.eam.specialty.api.*;
import com.plant.eam.specialty.api.ProfessionalModel.*;
import com.plant.eam.specialty.spi.*;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import tools.jackson.databind.*;

@Service
@Transactional
@NoDataScope(reason = "按当前任职和动作权限逐件核对原件范围，系统回执仅按绑定来源和持久化版本办理")
public class JointInspection {
    private static final int FULL_PERCENT = 100;

    private final ProfessionalStore s;
    private final ComplianceStore store;
    private final QualificationApi certificates;
    private final OrgQueryApi people;
    private final DataScopeChecker scope;
    private final NumberingApi numbers;
    private final com.plant.eam.maint.api.ProjectExecutionApi work;
    private final ObjectProvider<NdtProjectSource> projects;
    private final MeterValidityApi meters;

    private final DictionaryApi dictionary;

    public JointInspection(
            ProfessionalStore s,
            ComplianceStore store,
            QualificationApi certificates,
            OrgQueryApi people,
            DataScopeChecker scope,
            NumberingApi numbers,
            com.plant.eam.maint.api.ProjectExecutionApi work,
            ObjectProvider<NdtProjectSource> projects,
            MeterValidityApi meters,
            DictionaryApi dictionary) {
        this.dictionary = dictionary;
        this.s = s;
        this.store = store;
        this.certificates = certificates;
        this.people = people;
        this.scope = scope;
        this.numbers = numbers;
        this.work = work;
        this.projects = projects;
        this.meters = meters;
    }

    public void weldingProject(SpecPlan p) {
        require(text(p.projectQualification) && !"CERT_WELDER".equals(p.projectQualification));
        var item = dictionary.requireEnabledForReference("WELD_PROJECT", p.projectQualification);
        var fields = item.extra();
        expect(
                p.method.equals(fields.get("method"))
                        && p.material.equals(fields.get("material"))
                        && p.size.equals(fields.get("size")));
    }

    private boolean eligible(SpecFile f, UUID person, LocalDate day, boolean welding) {
        if (!scope.canRead("ORG_PERSON", person)) return false;
        String type = welding ? "CERT_WELDER" : "CERT_NDT";
        return qualified(
                certificates.isValid(person, type, day, f.location, f.specialty),
                !welding
                        || certificates.isValid(
                                person, f.plan.projectQualification, day, f.location, f.specialty));
    }

    public List<SpecPerson> candidates(SpecFile f, LocalDate day, boolean welding) {
        require(day != null && !day.isAfter(store.today()));
        if (welding && !"WELD".equals(f.plan.kind) || !s.may(welding ? "WELD" : "NDT", false))
            throw denied();
        if (welding) weldingProject(f.plan);
        return certificates
                .qualifiedPersons(
                        welding ? "CERT_WELDER" : "CERT_NDT", f.location, day, f.specialty)
                .stream()
                .filter(p -> eligible(f, p.id(), day, welding))
                .map(p -> new SpecPerson(p.id(), p.name()))
                .toList();
    }

    private void verifySource(SpecFile f) {
        boolean match =
                switch (f.sourceType) {
                    case "WO" -> {
                        var w = work.read(f.source);
                        yield w.version() == f.sourceVersion
                                && f.plan.equipment.equals(w.equipment())
                                && f.location.equals(w.location());
                    }
                    case "PROJECT" ->
                            projects.getObject()
                                    .includes(f.source, f.sourceVersion, f.plan.equipment);
                    case "COMPLIANCE" -> {
                        var t = store.task(f.source, false);
                        yield t.version() == f.sourceVersion
                                && t.equipment().equals(f.plan.equipment)
                                && "SE_INSPECTION".equals(t.definition().kind());
                    }
                    default -> false;
                };
        if (!match) throw missing();
    }

    public void act(SpecFile f, String action, SpecInput c, LocalDate day) {
        switch (action) {
            case "weld", "repair" -> {
                require(text(c.note));
                if ("WELD".equals(f.plan.kind)) {
                    require(c.person != null && f.plan.method.equals(c.method));
                    weldingProject(f.plan);
                    expect(eligible(f, c.person, day, true));
                    if ("weld".equals(action)) {
                        f.welder = c.person;
                        f.weldOrg = people.person(c.person).orgUnitId();
                        require(f.weldOrg != null);
                    }
                }
                f.heat = null;
                if ("repair".equals(action)) {
                    f.repairs++;
                    f.status = "REPAIRED";
                } else f.status = "WELDED";
            }
            case "heat" -> {
                require(text(c.note));
                f.heat = c.note;
            }
            case "commission" -> {
                require(
                        text(c.sourceType)
                                && c.source != null
                                && c.sourceVersion != null
                                && text(c.method)
                                && text(c.standard)
                                && text(c.agency)
                                && text(c.grade)
                                && c.ratio != null
                                && c.ratio.signum() > 0
                                && c.ratio.compareTo(BigDecimal.valueOf(FULL_PERCENT)) <= 0);
                f.source = c.source;
                f.sourceType = c.sourceType;
                f.sourceVersion = c.sourceVersion;
                verifySource(f);
                f.method = c.method;
                f.standard = c.standard;
                f.grade = c.grade;
                f.agency = c.agency;
                f.ratio = c.ratio;
                f.number = numbers.next("NDT_REQUEST", Map.of());
                f.status = "DRAFT";
            }
            case "issue" -> {
                verifySource(f);
                f.status = "ISSUED";
            }
            case "test" -> {
                if (Boolean.TRUE.equals(f.plan.heatRequired)) expect(text(f.heat));
                f.status = "TESTING";
            }
            case "report" -> {
                ProfessionalMeasurements.report(c);
                require(
                        c.person != null
                                && text(c.grade)
                                && text(c.note)
                                && f.method.equals(c.method));
                expect(eligible(f, c.person, day, false));
                f.certificate =
                        c.instrument == null
                                ? null
                                : certificate(c.instrument, day, meters.check(c.instrument, day));
                boolean pass = ProfessionalMeasurements.reported(c);
                f.result = c.conclusion;
                f.firstPass = firstPass(f.firstPass, pass);
                f.round++;
                f.attachment = c.attachment;
                f.report = c.report;
                f.observed = c.observed;
                f.status = pass ? "REPORTED" : "RECTIFY";
                f.finding = pass ? null : c.note;
            }
            case "close" -> {
                expect("PASS".equals(f.result) && f.attachment != null);
                f.status = "CLOSED";
            }
            default -> throw conflict();
        }
    }
}
