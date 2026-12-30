package com.plant.eam.project.app;

import static com.plant.eam.project.app.ProjectStore.*;
import static com.plant.eam.project.domain.ProjectRules.*;

import com.plant.eam.approval.api.*;
import com.plant.eam.asset.api.*;
import com.plant.eam.audit.api.*;
import com.plant.eam.authz.api.*;
import com.plant.eam.common.*;
import com.plant.eam.common.security.*;
import com.plant.eam.config.api.*;
import com.plant.eam.contractor.api.ProjectAdmissionApi;
import com.plant.eam.iam.api.*;
import com.plant.eam.lifecycle.api.*;
import com.plant.eam.lifecycle.spi.ProjectTransfer.*;
import com.plant.eam.maint.api.ProjectExecutionApi;
import com.plant.eam.moc.api.MocApi;
import com.plant.eam.moc.api.MocApi.CreateMocCmd;
import com.plant.eam.notify.api.*;
import com.plant.eam.org.api.*;
import com.plant.eam.pm.api.*;
import com.plant.eam.project.api.*;
import com.plant.eam.project.api.ProjectModel.*;
import com.plant.eam.rule.api.*;
import java.time.*;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import tools.jackson.databind.*;

@Service
@Transactional
@NoDataScope(reason = "按当前任职和动作权限逐件核对原件范围，系统回执仅按绑定来源和持久化版本办理")
public class ProjectReadiness {
    private final ProjectStore s;
    private final ProjectExecutionApi work;
    private final ProjectAdmissionApi admission;
    private final MocApi moc;
    private final com.plant.eam.specialty.api.EquipmentInspectionApi inspections;
    private final ProjectChanges changes;
    private final DataScopeChecker scope;
    private final Ids ids;

    public ProjectReadiness(
            ProjectStore s,
            ProjectExecutionApi work,
            ProjectAdmissionApi admission,
            MocApi moc,
            com.plant.eam.specialty.api.EquipmentInspectionApi inspections,
            ProjectChanges changes,
            DataScopeChecker scope,
            Ids ids) {
        this.s = s;
        this.work = work;
        this.admission = admission;
        this.moc = moc;
        this.inspections = inspections;
        this.changes = changes;
        this.scope = scope;
        this.ids = ids;
    }

    static boolean reviewed(ProjectFile f) {
        return !f.reviews.isEmpty() && "APPROVED".equals(f.reviews.getLast().result());
    }

    void review(ProjectFile f, ProjectCommand c) {
        var old = f.reviews.getLast();
        check(
                "SUBMITTED".equals(old.result())
                        && Set.of("APPROVED", "RETURNED").contains(text(c.kind())));
        expect(
                !old.submittedBy().equals(s.actor().id())
                        && c.sourceVersion() != null
                        && c.sourceVersion() == old.revision());
        f.reviews.set(
                f.reviews.size() - 1,
                new Review(
                        old.revision(),
                        old.proposal(),
                        old.submittedBy(),
                        c.kind(),
                        s.actor().id(),
                        text(c.note())));
    }

    void briefing(ProjectFile f, ProjectCommand c) {
        check(
                reviewed(f)
                        && Set.of("TECH", "SAFETY").contains(text(c.kind()))
                        && c.people() != null
                        && !c.people().isEmpty()
                        && c.company() != null
                        && f.contracts.stream().anyMatch(a -> c.company().equals(a.company())));
        var people = c.people().stream().distinct().toList();
        check(people.size() == c.people().size());
        for (var person : people) expect(admission.eligible(person, c.company(), f.location));
        f.briefings.add(
                new Briefing(
                        ids.newId(),
                        f.reviews.size(),
                        c.kind(),
                        text(c.note()),
                        c.company(),
                        people,
                        List.of(),
                        s.actor().id()));
    }

    private boolean signed(ProjectFile f, UUID company) {
        var tech = new HashSet<UUID>();
        var safe = new HashSet<UUID>();
        for (var b : f.briefings) {
            if (!company.equals(b.company()) || b.revision() != f.reviews.size()) continue;
            if (!b.signed().containsAll(b.attendees())) return false;
            (b.kind().equals("TECH") ? tech : safe).addAll(b.signed());
        }
        return !tech.isEmpty()
                && tech.equals(safe)
                && tech.stream().allMatch(p -> admission.eligible(p, company, f.location));
    }

    boolean permits(ProjectFile f) {
        return !f.settings.needsMoc()
                || f.moc != null
                        && f.mocVersion != null
                        && moc.status(
                                        f.moc,
                                        new CreateMocCmd(DOC, f.id, f.mocVersion),
                                        f.equipment != null ? f.equipment : f.location)
                                .permitted();
    }

    List<String> gaps(ProjectFile f) {
        var gaps = new ArrayList<String>();
        if (!reviewed(f)) gaps.add("项目负责人核对施工方案审查");
        if (f.settings.needsMoc() && (!s.hasExternal("moc:moc:view") || !permits(f)))
            gaps.add("变更负责人核对批准实施依据");
        if (f.contracts.isEmpty()) gaps.add("项目负责人核对施工单位及交底范围");
        for (var c : f.contracts) {
            if (c.company() == null || !s.hasExternal("contractor:company:view")) {
                gaps.add(c.winner() + " · 申请承包商准入或核对名录权限");
                continue;
            }
            var co = admission.company(c.company());
            if (!admitted(co.admitted(), co.suspended())) gaps.add(c.winner() + " · 请办理承包商准入");
            if (!s.hasExternal("contractor:person:view") || !signed(f, c.company()))
                gaps.add(c.winner() + " · 现场负责人核对同版技术和安全交底签认");
        }
        return gaps;
    }

    void prepare(ProjectFile f) {
        var revision = f.reviews.size();
        expect(
                gaps(f).isEmpty()
                        && ready(
                                f.settings.needsMoc(),
                                permits(f),
                                reviewed(f) ? revision : 0,
                                last(f, "TECH"),
                                last(f, "SAFETY")));
    }

    int last(ProjectFile f, String kind) {
        return f.briefings.stream()
                .filter(b -> kind.equals(b.kind()) && b.signed().containsAll(b.attendees()))
                .mapToInt(Briefing::revision)
                .max()
                .orElse(0);
    }

    void machine(ProjectFile f, ProjectCommand c) {
        ProjectSources.find(f, c.item());
        check(
                c.company() != null
                        && f.contracts.stream().anyMatch(a -> c.company().equals(a.company())));
        var m = admission.machine(c.target(), c.person(), c.company());
        expect(
                text(c.reference()).equals(m.serial())
                        && m.remaining().signum() > 0
                        && m.received().signum() > 0);
        f.machines.add(new MachineRef(c.item(), c.company(), m.pass(), m.line(), m.serial(), null));
    }

    public List<ProjectExecutionApi.Work> orders(ProjectFile f) {
        var result = new ArrayList<ProjectExecutionApi.Work>();
        for (var item : f.items)
            if (item.order() != null) {
                var w = work.read(item.order());
                if (!f.id.equals(w.project())
                        || !item.id().equals(w.item())
                        || !item.equipment().equals(w.equipment())
                        || !Objects.equals(item.location(), w.location())) throw hidden();
                result.add(w);
            }
        return result;
    }

    public boolean visible(ProjectFile f) {
        if ((f.equipment != null || !f.items.isEmpty()) && !s.hasExternal("asset:equipment:view")
                || (f.location != null || f.items.stream().anyMatch(i -> i.location() != null))
                        && !s.hasExternal("asset:location:view")) return false;
        if ("WO".equals(f.sourceType) && !s.hasExternal("maint:wo:view")
                || "HAZARD".equals(f.sourceType) && !s.hasExternal("hazard:hazard:view"))
            return false;
        if (f.moc != null && (!s.hasExternal("moc:moc:view") || !scope.canRead("MOC", f.moc)))
            return false;
        if (f.changes.stream()
                .anyMatch(
                        v ->
                                !scope.canRead("PRJ_CHANGE", v.id())
                                        || v.moc() != null
                                                && (!s.hasExternal("moc:moc:view")
                                                        || !scope.canRead("MOC", v.moc()))))
            return false;
        for (var c : f.contracts)
            if (c.company() != null && !admission.visible(c.company())) return false;
        if ((!f.briefings.isEmpty()
                        || !f.acceptance.isEmpty()
                        || f.changes.stream().anyMatch(v -> v.person() != null))
                && !s.hasExternal("contractor:person:view")) return false;
        if (f.machines.stream()
                .anyMatch(
                        m ->
                                !s.hasExternal("contractor:material:view")
                                        || !scope.canRead("MATERIAL_PASS", m.pass()))) return false;
        for (var x : f.items) {
            if (!scope.canRead("EQUIPMENT", x.equipment())
                    || x.location() != null && !scope.canRead("ASSET_LOCATION", x.location())
                    || x.order() != null
                            && (!s.hasExternal("maint:wo:view") || !scope.canRead("WO", x.order()))
                    || x.backlog() != null
                            && (!s.hasExternal("pm:backlog:view")
                                    || !scope.canRead("PM_BACKLOG", x.backlog()))) return false;
        }
        return true;
    }

    public List<SiteCheck> readiness(ProjectFile f, List<ProjectExecutionApi.Work> orders) {
        var result = new ArrayList<SiteCheck>();
        if (!Set.of("APPLY", "APPROVAL", "DESIGN").contains(f.status)) {
            var gaps = gaps(f);
            result.add(new SiteCheck(f.id, gaps.isEmpty() ? "准备材料齐全" : "待补准备材料", gaps));
        }
        for (var x : f.items) {
            var missing = new ArrayList<String>();
            if (x.order() == null) missing.add("未生成施工工单");
            else if (orders.stream().noneMatch(o -> x.order().equals(o.id()) && o.holdReleased()))
                missing.add("工单尚无验收关闭依据");
            if (s.hasExternal("specialty:se:view") && s.hasExternal("specialty:compliance:view")) {
                var basis = inspections.basis(x.equipment());
                if (basis.blocked() || !basis.outstanding().isEmpty()) missing.add("设备有禁用或待查检验项目");
            } else missing.add("缺少专业检验回读权限");
            for (var line : f.machines)
                if (line.item().equals(x.id())) {
                    var m = admission.machine(line.pass(), line.line(), line.company());
                    if (!line.serial().equals(m.serial()) || m.remaining().signum() <= 0)
                        missing.add(line.serial() + " · 实收或在厂记录不符");
                    missing.add(line.serial() + " · 尚无专业准用结论");
                }
            if (f.machines.stream().noneMatch(m -> x.id().equals(m.item()))) missing.add("机具适用性待核");
            missing.add("现场人员、当日交底、作业票及隔离原件待核，禁止开工");
            result.add(new SiteCheck(x.id(), x.completion() == null ? "未放行" : "已回传工单验收", missing));
        }
        return result;
    }

    void accept(ProjectFile f, ProjectCommand c) {
        var x = ProjectSources.find(f, c.item());
        expect(x.order() != null);
        var w = work.read(x.order());
        expect(
                Set.of("IN_PROGRESS", "PENDING_ACCEPTANCE", "CLOSED").contains(w.state())
                        && f.id.equals(w.project())
                        && x.id().equals(w.item()));
        check(
                Set.of("HIDDEN", "H", "W", "R").contains(text(c.kind()))
                        && Set.of("PASSED", "FAILED").contains(text(c.reference())));
        check(
                c.company() != null
                        && f.contracts.stream().anyMatch(a -> c.company().equals(a.company()))
                        && c.person() != null
                        && admission.eligible(c.person(), c.company(), x.location()));
        f.acceptance.add(
                new Acceptance(
                        ids.newId(),
                        x.id(),
                        c.kind(),
                        c.reference(),
                        text(c.note()),
                        c.company(),
                        c.person(),
                        null,
                        s.actor().id()));
    }
}
