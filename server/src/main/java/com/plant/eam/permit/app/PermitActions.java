package com.plant.eam.permit.app;

import static com.plant.eam.permit.app.PermitStore.*;
import static com.plant.eam.permit.domain.PermitHistory.*;
import static com.plant.eam.permit.domain.PermitRules.*;

import com.plant.eam.approval.api.*;
import com.plant.eam.asset.api.*;
import com.plant.eam.audit.api.*;
import com.plant.eam.authz.api.*;
import com.plant.eam.common.*;
import com.plant.eam.common.security.*;
import com.plant.eam.config.api.*;
import com.plant.eam.contractor.api.*;
import com.plant.eam.feature.api.*;
import com.plant.eam.iam.api.*;
import com.plant.eam.lifecycle.api.*;
import com.plant.eam.maint.api.*;
import com.plant.eam.notify.api.*;
import com.plant.eam.org.api.*;
import com.plant.eam.permit.api.PermitModel.*;
import com.plant.eam.rule.api.*;
import com.plant.eam.specialty.api.*;
import com.plant.eam.specialty.api.EnergyApi.*;
import java.time.*;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import tools.jackson.databind.*;

@Service
@Transactional
@NoDataScope(reason = "按当前任职和动作权限逐件核对原件范围，系统回执仅按绑定来源和持久化版本办理")
public class PermitActions {
    private final PermitStore s;
    private final PermitChecks checks;
    private final SiteEvidenceApi site;
    private final QualificationApi qualifications;

    public PermitActions(
            PermitStore s,
            PermitChecks checks,
            SiteEvidenceApi site,
            QualificationApi qualifications) {
        this.s = s;
        this.checks = checks;
        this.site = site;
        this.qualifications = qualifications;
    }

    public String permission(String a) {
        return switch (a) {
            case "gas" -> "gas:test";
            case "patrol" -> "permit:patrol";
            case "reconcile", "backup", "external", "exempt", "external-close" -> "permit:external";
            case "plan", "audit-plan", "approve-plan" -> "isoplan:edit";
            case "lock", "verify", "release", "review-release", "released" -> "isolation:execute";
            case "submit", "return", "copy", "cancel", "apply" -> "permit:apply";
            case "jha" -> "jha:edit";
            default -> "day:handover";
        };
    }

    public String post(String action, String target) {
        return "issue".equals(action) ? target : action;
    }

    public Optional<SiteEvidenceApi.Proof> auth(PermitFile f, String action, String target) {
        return site.authority(f.equipment, f.location, post(action, target), f.tier);
    }

    private boolean employee(PermitFile f, CurrentUser u, String role) {
        return f.roster.stream()
                .anyMatch(
                        v ->
                                role.equals(v.role())
                                        && v.company() == null
                                        && v.person().equals(u.personId()));
    }

    private boolean qualified(PermitFile f, CurrentUser u, String key) {
        var code = f.policy.quals().get(key);
        return code == null || qualifications.isValid(u.personId(), code, day(s.now()), f.location);
    }

    private boolean distinct(PermitFile f, CurrentUser u, String a, String target) {
        var last = last(f, a, target);
        return last != null && !last.actor().equals(u.id()) && !last.person().equals(u.personId());
    }

    public UUID participant(PermitFile f, String action, String target) {
        return switch (action) {
            case "issue" -> "commit".equals(target) ? role(f, "LEADER") : null;
            case "brief", "personal-lock", "unlock" -> UUID.fromString(target);
            case "leader", "clear", "unfinished", "blind-party" -> role(f, "LEADER");
            default -> null;
        };
    }

    public PermitPerson member(PermitFile f, UUID person) {
        return f.roster.stream()
                .filter(v -> v.person().equals(person))
                .findFirst()
                .orElseThrow(PermitStore::hidden);
    }

    private boolean eligible(
            PermitFile f, CurrentUser u, String a, String t, SiteEvidenceApi.Proof auth) {
        var person = u.personId();
        var subject = participant(f, a, t);
        if (subject != null) {
            var field = member(f, subject);
            if (field.company() != null)
                return "EX_PAD".equals(u.deviceKind())
                        && !person.equals(subject)
                        && auth.facts().path("witness").asBoolean(false);
            if (!person.equals(subject)) return false;
        }
        if (!qualified(f, u, post(a, t))) return false;
        return switch (a) {
            case "apply" -> person.equals(f.applicant);
            case "gas" -> employee(f, u, "TESTER") && qualified(f, u, "TESTER");
            case "guard", "gas-watch", "enter", "exit", "tool-in", "tool-out" ->
                    employee(f, u, "GUARD") && qualified(f, u, "GUARD");
            case "gas-review" ->
                    !person.equals(role(f, "GUARD"))
                            && distinct(f, u, "gas", t)
                            && distinct(f, u, "gas-watch", t);
            case "review-measure" ->
                    !"YES".equals(f.plan.choices().get(t)) || distinct(f, u, "measure", t);
            case "allow" -> distinct(f, u, "inspect", t);
            case "audit-plan" -> distinct(f, u, "plan", null);
            case "approve-plan" -> distinct(f, u, "audit-plan", null);
            case "verify" -> distinct(f, u, "lock", t);
            case "review-release" -> distinct(f, u, "release", t);
            case "blind-owner" -> distinct(f, u, "blind-party", null);
            case "accept" -> distinct(f, u, "clear", null);
            case "close", "authorize" -> qualified(f, u, "owner");
            case "personal-lock", "unlock", "brief", "leader", "clear", "unfinished" ->
                    person.equals(subject);
            case "blind-party" -> person.equals(subject);
            case "territory" -> distinct(f, u, "project", null);
            case "supervisor" -> distinct(f, u, "leader", null);
            case "issue" -> {
                if (t.equals("commit")) yield true;
                if (!approver(person, f.applicant, role(f, "GUARD"), true)
                        || person.equals(role(f, "LEADER"))
                        || f.history.stream()
                                .anyMatch(
                                        l ->
                                                l.action().equals("issue")
                                                        && l.actor().equals(u.id()))) yield false;
                var hot =
                        Map.of("special", "HOT.SPECIAL", "safety", "HOT.L1", "owner", "HOT.L2")
                                .get(t);
                yield hot == null
                        || f.parts.stream().noneMatch(p -> hot.equals(p.type() + "." + p.grade()))
                        || qualified(f, u, hot);
            }
            case "start", "resume" -> {
                if (a.equals("resume") && f.shift == 0) yield true;
                if (f.shift > 1 && f.started != null)
                    yield qualified(f, u, "GUARD")
                            && (employee(f, u, "GUARD")
                                    || auth.facts().path("shiftLeader").asBoolean(false));
                yield switch (f.tier) {
                    case "B" -> employee(f, u, "GUARD") && qualified(f, u, "GUARD");
                    case "A" ->
                            qualified(f, u, "safety")
                                    && (last(f, "issue", "safety").person().equals(person)
                                            || auth.facts()
                                                    .path("writtenDelegation")
                                                    .asBoolean(false));
                    case "SPECIAL" ->
                            qualified(f, u, "special")
                                    && last(f, "issue", "special").person().equals(person);
                    default -> false;
                };
            }
            default -> true;
        };
    }

    public boolean stoppable(PermitFile f, CurrentUser u) {
        return !FINISHED.contains(f.status)
                && !"DRAFT".equals(f.status)
                && s.hasRight(u, "permit:stop")
                && s.writableBy(u, f.id);
    }

    public List<PermitChoice> choices(PermitFile f, CurrentUser u, boolean enabled) {
        var result = new ArrayList<PermitChoice>();
        if (!s.writableBy(u, f.id)) return result;
        boolean live = s.now().isBefore(f.deadline);
        if (stoppable(f, u)) result.add(new PermitChoice("stop", "", "立即叫停并撤离", List.of(), false));
        class Options {
            void add(String a, String t, String title) {
                if (!s.hasRight(u, permission(a))) return;
                if (("unlock".equals(a) && "ACTIVE".equals(f.status))
                        || ("release".equals(a) && !locks(f).isEmpty())) return;
                var proof = auth(f, a, t).orElse(null);
                if (proof == null || !eligible(f, u, a, t, proof)) return;
                var person = participant(f, a, t);
                result.add(
                        new PermitChoice(
                                a,
                                t,
                                title,
                                f.policy.clauses().getOrDefault(post(a, t), List.of()),
                                person != null && member(f, person).company() != null));
            }

            void add(String action, String title) {
                add(action, "", title);
            }

            void once(String action, String target, String title) {
                if (!done(f, action, target)) add(action, target, title);
            }
        }
        var o = new Options();
        if (f.frozen) {
            o.add("reconcile", "核对切换前后原件");
            return result;
        }
        if (!f.plan.mode().equals("INTERNAL")) {
            if (FINISHED.contains(f.status)) return result;
            if ("DRAFT".equals(f.status)) {
                if ("EXEMPT".equals(f.plan.mode())) o.add("exempt", "属地核准免办");
                else if (!enabled) o.add("backup", "按预案启用备用办理");
            } else if (live && "PAUSED".equals(f.status) && "EXEMPT".equals(f.plan.mode()))
                o.add("exempt", "复核免办及本班条件");
            else if (live
                    && "EXTERNAL".equals(f.plan.mode())
                    && Set.of("BACKUP", "PAUSED").contains(f.status)
                    && !enabled) o.add("external", "核实外部原票与本班条件");
            else if ("ACTIVE".equals(f.status)) o.add("external-close", "核实办结和实际解除");
            if (!"DRAFT".equals(f.status) && !"ACTIVE".equals(f.status))
                o.add("external-close", "核实办结和实际解除");
            o.add("cancel", "记录取消依据");
            return result;
        }
        if (!enabled) return result;
        if (!FINISHED.contains(f.status)
                && !"RETURNING".equals(f.status)
                && !"ACCEPTED".equals(f.status)) o.add("cancel", "安全交回并取消");
        if ("DRAFT".equals(f.status)) {
            if (live) o.add("apply", "属地申请");
            o.add("return", "退回重办");
            return result;
        }
        for (var person : locks(f)) o.add("unlock", person.toString(), "摘个人锁");
        if (FINISHED.contains(f.status)) {
            if ("RETURNED".equals(f.status) || done(f, "released", null)) return result;
            if (!authorized(f)) o.add("authorize", "授权解除");
            else {
                o.once("trial", "", "试车授权");
                if (done(f, "trial", null)) o.once("trial-result", "", "试车实际结果");
                for (var p : f.plan.points())
                    if (done(f, "lock", p.point())) {
                        if (!done(f, "release", p.point())) o.add("release", p.point(), "逐点解除");
                        else o.once("review-release", p.point(), "复核实际解除");
                    }
                if (actual(f) && (!done(f, "trial", null) || done(f, "trial-result", null)))
                    o.add("released", "核实全部解除回执");
            }
            return result;
        }
        if ("RETURNING".equals(f.status)) {
            o.add("accept", "属地验收");
            o.add("reject", "退回清场");
            return result;
        }
        if ("ACCEPTED".equals(f.status)) {
            o.add("close", "负责人关票");
            return result;
        }
        if (Set.of("ACTIVE", "PAUSED", "EXPIRED").contains(f.status) && f.started != null) {
            o.add("unfinished", "未完安全交回");
            if (blind(f.plan)) {
                o.once("blind-party", f.plan.blind().toString(), "施工方逐块验收");
                if (done(f, "blind-party", null))
                    o.once("blind-owner", f.plan.blind().toString(), "属地逐块验收");
            }
            o.add("clear", "清场交回");
            for (var v : open(f, "enter", "exit")) o.add("exit", v, "人员离开");
            for (var v : open(f, "tool-in", "tool-out")) o.add("tool-out", v, "工具带出");
        }
        if (!writable(f.status, "progress", live)) return result;
        if ("PREPARE".equals(f.status)) {
            o.once("jha", "", "核定现场危害分析与方案");
            for (var item : checks.requiredMeasures(f)) {
                if ("YES".equals(f.plan.choices().get(item)) && !done(f, "measure", item))
                    o.add("measure", item, "落实措施");
                else o.once("review-measure", item, "属地复核措施");
            }
            for (var machine : f.plan.machines()) {
                if (!done(f, "inspect", machine.serial()))
                    o.add("inspect", machine.serial(), "专业到场查验");
                else o.once("allow", machine.serial(), "属地准用");
            }
            if (f.plan.project() != null) {
                o.once("project", "", "项目负责人确认");
                if (done(f, "project", null)) o.once("territory", "", "属地开工核准");
            }
            for (var source : f.radiation) o.once("radiation", source.toString(), "核定放射源防护");
            if (!f.plan.points().isEmpty()) {
                if (!done(f, "plan", null)) o.add("plan", "编制隔离方案");
                else if (!done(f, "audit-plan", null)) o.add("audit-plan", "专业审核方案");
                else if (!done(f, "approve-plan", null)) o.add("approve-plan", "属地批准方案");
                else
                    for (var point : f.plan.points()) {
                        if (!done(f, "lock", point.point())) o.add("lock", point.point(), "上锁挂牌");
                        else o.once("verify", point.point(), "独立验证");
                    }
            }
            o.add("submit", "提交签发");
        }
        if (Set.of("SIGNING", "PREPARE").contains(f.status)) {
            if (f.plan.documents().isEmpty()
                    && locks(f).isEmpty()
                    && f.plan.points().stream().noneMatch(p -> done(f, "lock", p.point())))
                o.add("return", "退回重办");
            if ("SIGNING".equals(f.status))
                f.approvals.stream()
                        .filter(v -> !done(f, "issue", v))
                        .findFirst()
                        .ifPresent(step -> o.add("issue", step, "分项签认"));
        }
        if (!f.plan.points().isEmpty() && done(f, "approve-plan", null))
            for (var id : members(f))
                if (!locks(f).contains(id)) o.add("personal-lock", id.toString(), "挂个人锁");
        for (int n = 0; n < f.plan.gases().size(); n++) {
            var v = latest(f, n);
            var key = Integer.toString(n);
            o.add("gas", key, "采样与检测");
            if (v != null && v.valid()) {
                var watch = last(f, "gas-watch", key);
                var review = last(f, "gas-review", key);
                if (watch == null || watch.at().isBefore(v.received()))
                    o.add("gas-watch", key, "监护人核对");
                else if (review == null || review.at().isBefore(watch.at()))
                    o.add("gas-review", key, "审批人复查");
            }
        }
        if (!Set.of("ISSUED", "ACTIVE", "PAUSED", "UNFINISHED").contains(f.status)) return result;
        if (!"ACTIVE".equals(f.status)) {
            if ("PAUSED".equals(f.status) || "UNFINISHED".equals(f.status)) {
                o.add("change-member", "交接人员并重新交底");
                o.add("recheck", "复核条件、风险和措施");
                if (!afterStop(f, "recheck")) return result;
                if (Set.of("PREPARE", "SIGNING").contains(Objects.toString(f.pausedFrom, ""))) {
                    o.add("resume", "恢复办理");
                    return result;
                }
            }
            o.add("handover", "交出现场与当班交接");
            if (liveShift(f, s.now())) {
                if (!shiftDone(f, "leader", null)) o.add("leader", "负责人交底");
                else if (!shiftDone(f, "supervisor", null)) o.add("supervisor", "带班人员共同交底");
                else {
                    for (var id : members(f))
                        if (!signed(f).contains(id)) o.add("brief", id.toString(), "本人签认");
                    o.add("guard", "监护到岗");
                    if (briefed(members(f), signed(f), true) && guarded(f, s.now())) {
                        if ("ISSUED".equals(f.status)) o.add("start", "当班开工确认");
                        else o.add("resume", "现场复工确认");
                    }
                }
            }
        } else {
            o.add("guard", "确认监护在岗");
            o.add("patrol", "巡回监督");
            o.add("interrupt", "中断或换班");
            if (has(f, "SPACE")) {
                for (var id : members(f))
                    if (!id.equals(role(f, "GUARD"))
                            && !open(f, "enter", "exit").contains(id.toString()))
                        o.add("enter", id.toString(), "人员进入");
                o.add("tool-in", "工具带入");
            }
        }
        return result;
    }
}
