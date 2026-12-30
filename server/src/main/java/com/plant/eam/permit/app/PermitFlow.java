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
import com.plant.eam.maint.api.WorkSiteApi.WorkSite;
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
public class PermitFlow {
    private static final int NOTE_LENGTH = 1000;

    private final PermitStore s;
    private final PermitChecks checks;
    private final EnergyApi energy;
    private final PermitActions actions;
    private final PermitSigning signing;
    private final ProjectAdmissionApi admission;

    public PermitFlow(
            PermitStore s,
            PermitChecks checks,
            EnergyApi energy,
            PermitActions actions,
            PermitSigning signing,
            ProjectAdmissionApi admission) {
        this.s = s;
        this.checks = checks;
        this.energy = energy;
        this.actions = actions;
        this.signing = signing;
        this.admission = admission;
    }

    private String purpose(String action, boolean field) {
        if (field) return "PERMIT_FIELD";
        return switch (action) {
            case "issue" -> "PERMIT_ISSUE";
            case "start", "resume" -> "PERMIT_START";
            case "clear", "accept", "close", "cancel", "unfinished" -> "PERMIT_RETURN";
            case "handover", "leader", "supervisor", "brief" -> "PERMIT_HANDOVER";
            case "gas", "gas-watch", "gas-review" -> "PERMIT_GAS";
            case "lock",
                    "verify",
                    "personal-lock",
                    "unlock",
                    "authorize",
                    "release",
                    "review-release",
                    "released" ->
                    "PERMIT_ISOLATION";
            default -> "PERMIT_FIELD";
        };
    }

    static void pause(PermitFile f, Instant at) {
        if (!"PAUSED".equals(f.status)) f.pausedFrom = f.status;
        f.status = alarm(f.status, false);
        f.paused = at;
        f.guarded = null;
        f.shiftEnd = at;
    }

    private void verifyExternal(PermitFile f, WorkSite work, boolean close) {
        checks.scope(f, work);
        var p = f.plan;
        var exemption = "EXEMPT".equals(p.mode());
        var proof = checks.proof(f, f.id, close ? "FINISH" : exemption ? "EXEMPTION" : "ORIGINAL");
        var facts = proof.facts();
        check(
                facts.path("number").asText().equals(p.external())
                        && facts.path("verified").asBoolean(false)
                        && facts.path("order").asText().equals(work.order().toString())
                        && facts.path("location").asText().equals(work.location().toString()),
                "外部原件、工作范围或核实结果不符");
        if (close) {
            check(
                    facts.path("closed").asBoolean(false)
                            && facts.path("complete").asBoolean(false)
                            && facts.path("released").asBoolean(false),
                    "未核实原票办结、实际解除和完工");
            f.status = "CLOSED";
            f.closed = s.now();
            return;
        }
        if (exemption)
            check(
                    work.required().isEmpty()
                            && f.parts.stream().allMatch(v -> v.type().equals("OTHER"))
                            && facts.path("listed").asBoolean(false)
                            && facts.path("lowRisk").asBoolean(false),
                    "免办清单不适用");
        else
            check(
                    !s.enabled()
                            && done(f, "backup", null)
                            && facts.path("issued").asBoolean(false)
                            && facts.path("isolated").asBoolean(false),
                    "须核实备用流程、正式签批与隔离情况");
        check(
                facts.path("shift").asBoolean(false)
                        && !s.now().isBefore(p.start())
                        && s.now().isBefore(f.deadline),
                "未核实当前班次或已过期");
        boolean first = f.started == null;
        if (!first)
            check(
                    f.paused != null
                            && proof.from().isAfter(f.paused)
                            && facts.path("unchanged").asBoolean(false),
                    "须重新核实本班人员、时间及原票条件");
        f.status = "ACTIVE";
        f.started = s.now();
        f.shift++;
        f.shiftEnd = earlier(proof.until(), first ? earlier(p.shiftEnd(), f.deadline) : f.deadline);
        check(s.now().isBefore(f.shiftEnd), "本班已结束");
    }

    private void update(PermitFile f, WorkSite work, String action, PermitInput c, CurrentUser u) {
        var now = s.now();
        var p = f.plan;
        var t = c.target();
        switch (action) {
            case "apply" -> {
                checks.scope(f, work);
                f.status = "PREPARE";
            }
            case "return" -> {
                check(
                        locks(f).isEmpty()
                                && p.points().stream().noneMatch(v -> done(f, "lock", v.point()))
                                && checks.links(f, false).stream()
                                        .allMatch(v -> "CLOSED".equals(v.state())),
                        "已有执行记录须安全交回后取消");
                f.status = "RETURNED";
                f.closed = now;
            }
            case "submit", "issue" -> {
                check(done(f, "jha", null), "请先核定现场危害分析");
                checks.ready(f, work, false);
                if (action.equals("submit")) f.status = "SIGNING";
                else if (t.equals(f.approvals.getLast())) f.status = "ISSUED";
            }
            case "measure",
                    "review-measure",
                    "plan",
                    "audit-plan",
                    "approve-plan",
                    "jha",
                    "inspect",
                    "allow",
                    "project",
                    "territory",
                    "radiation",
                    "personal-lock",
                    "lock" -> {
                checks.scope(f, work);
                if (action.equals("lock")) {
                    check(filled(c.lockNo()) && filled(c.tagNo()), "请登记锁号和牌号");
                    var point =
                            p.points().stream()
                                    .filter(v -> v.point().equals(t))
                                    .findFirst()
                                    .orElseThrow();
                    if (point.document() != null) {
                        var doc = energy.original(point.document());
                        check(
                                doc.status.equals("IN_FORCE") && doc.plan.due().isAfter(now),
                                "停电、验电和属地回执未完成");
                        if ("POWER".equals(point.kind()))
                            check(
                                    doc.log.stream()
                                            .anyMatch(
                                                    step ->
                                                            step.action().equals("tag")
                                                                    && step.result()
                                                                            .outcome()
                                                                            .equals("PASS")
                                                                    && c.lockNo()
                                                                            .equals(
                                                                                    step.result()
                                                                                            .lockNo())
                                                                    && c.tagNo()
                                                                            .equals(
                                                                                    step.result()
                                                                                            .tagNo())),
                                    "锁牌与实际停电回执不一致");
                    }
                }
                if (action.equals("personal-lock"))
                    check(
                            filled(c.lockNo())
                                    && locks(f).stream()
                                            .noneMatch(
                                                    id ->
                                                            last(f, "personal-lock", id.toString())
                                                                    .input()
                                                                    .lockNo()
                                                                    .equals(c.lockNo())),
                            "个人锁缺失或重复");
            }
            case "verify", "review-release" ->
                    check(Set.of("PASS", "FAIL").contains(c.outcome()), "请如实填写验证结果");
            case "unlock" -> {
                check(
                        !"ACTIVE".equals(f.status)
                                && last(f, "personal-lock", t).input().lockNo().equals(c.lockNo()),
                        "先停工并核对个人锁");
            }
            case "gas" -> {
                check(
                        c.sample() != null && Integer.toString(c.sample().index()).equals(t),
                        "测点不匹配");
                var reading = checks.read(f, c.sample(), u);
                f.readings.add(reading);
                if (!reading.valid()) pause(f, now);
            }
            case "gas-watch", "gas-review" -> {
                var row = latest(f, Integer.parseInt(t));
                check(
                        row != null && row.valid() && !u.personId().equals(row.tester()),
                        "检测记录无效或复核人与检测人重复");
            }
            case "handover" -> {
                check(
                        c.shiftEnd() != null && c.shiftEnd().isAfter(now) && emptied(f),
                        "交接时段或受限空间清点有误");
                checks.people(f);
                var shift = checks.proof(f, f.id, "SHIFT");
                check(
                        shift.facts().path("confirmed").asBoolean(false)
                                && !c.shiftEnd().isAfter(shift.until()),
                        "缺当班核准或已跨班");
                f.shift++;
                f.shiftEnd = earlier(c.shiftEnd(), f.deadline);
                f.guarded = null;
            }
            case "brief", "leader", "supervisor" -> checks.people(f);
            case "guard" -> f.guarded = now;
            case "start", "resume" -> {
                check(!now.isBefore(p.start()) && now.isBefore(f.deadline), "尚未到开始时间或已超期");
                if (action.equals("resume")) {
                    check(afterStop(f, "recheck"), "尚未完成现场复核");
                    var currentReview = checks.proof(f, f.id, "RECHECK");
                    check(
                            currentReview.from().isAfter(f.paused)
                                    && currentReview.facts().path("safe").asBoolean(false)
                                    && currentReview.facts().path("unchanged").asBoolean(false),
                            "复工前提已失效");
                }
                if (action.equals("resume")
                        && Set.of("PREPARE", "SIGNING")
                                .contains(Objects.toString(f.pausedFrom, ""))) {
                    checks.gas(f, false);
                    f.status = f.pausedFrom;
                    break;
                }
                check(
                        f.approvals.stream().allMatch(step -> done(f, "issue", step))
                                && briefed(members(f), signed(f), liveShift(f, now))
                                && guarded(f, now),
                        "缺签批、当班逐人交底或监护");
                checks.ready(f, work, false);
                var shift = checks.proof(f, f.id, "SHIFT");
                check(
                        !f.shiftEnd.isAfter(shift.until())
                                && shift.facts().path("confirmed").asBoolean(false),
                        "请核实当班实际条件");
                f.status = "ACTIVE";
                f.started = now;
            }
            case "enter", "tool-in" -> {
                check(guarded(f, now) && !overdue(f, now), "先停止作业并核实监护和检测");
                if (action.equals("tool-in"))
                    check(filled(t) && !open(f, "tool-in", "tool-out").contains(t), "工具已在场或缺编号");
                checks.ready(f, work, !"enter".equals(action));
            }
            case "exit", "tool-out" -> {}
            case "patrol" -> {
                check(Set.of("PASS", "ISSUE", "STOP").contains(c.outcome()), "请填写巡查结果");
                if (!"PASS".equals(c.outcome())) pause(f, now);
            }
            case "stop", "interrupt" -> {
                if (!"EXPIRED".equals(f.status)) pause(f, now);
            }
            case "recheck" -> {
                checks.scope(f, work);
                var proof = checks.proof(f, f.id, "RECHECK");
                check(
                        f.paused != null
                                && proof.from().isAfter(f.paused)
                                && proof.facts().path("unchanged").asBoolean(false)
                                && proof.facts().path("safe").asBoolean(false),
                        "条件变化须重新办票，未复核不得恢复");
            }
            case "change-member" -> {
                var v = c.member();
                check(
                        v != null
                                && v.person() != null
                                && filled(v.role())
                                && !v.role().equals("LEADER")
                                && emptied(f),
                        "负责人或范围变化须重办");
                if ("GUARD".equals(v.role())) {
                    check(
                            !v.person().equals(f.applicant)
                                    && !v.person().equals(role(f, "LEADER"))
                                    && !locks(f).contains(role(f, "GUARD"))
                                    && f.history.stream()
                                            .noneMatch(
                                                    e ->
                                                            e.action().equals("issue")
                                                                    && e.person()
                                                                            .equals(v.person())),
                            "原监护须交回锁具，新监护与申请、签批分人");
                    f.roster.removeIf(q -> q.role().equals("GUARD"));
                }
                check(!members(f).contains(v.person()), "人员已登记");
                checks.person(f, v);
                f.roster.add(v);
                pause(f, now);
            }
            case "unfinished" -> {
                check(emptied(f), "人员或工具未清点");
                pause(f, now);
                f.status = "UNFINISHED";
            }
            case "blind-party", "blind-owner" -> {
                checks.project(f, true);
                var accepted = checks.proof(f, p.blind(), "BLIND:" + f.id).facts();
                check(
                        accepted.path("verified").asBoolean(false)
                                && p.drawing().equals(accepted.path("drawing").asText())
                                && p.works().stream()
                                        .anyMatch(
                                                w ->
                                                        "OPEN".equals(w.type())
                                                                && w.grade()
                                                                        .equals(
                                                                                accepted.path(
                                                                                                "action")
                                                                                        .asText())),
                        "盲板、实际动作和位置图须一致");
            }
            case "clear" -> {
                check(emptied(f) && (!blind(p) || done(f, "blind-owner", null)), "人员、工具或盲板未核销");
                check(
                        checks.proof(f, f.id, "COMPLETION")
                                .facts()
                                .path("completed")
                                .asBoolean(false),
                        "实际作业尚未完成");
                f.status = "RETURNING";
            }
            case "accept" -> f.status = "ACCEPTED";
            case "reject" -> pause(f, now);
            case "close" -> {
                f.status = "CLOSED";
                f.closed = now;
            }
            case "cancel" -> {
                check(
                        emptied(f)
                                && checks.proof(f, f.id, "CANCELLATION")
                                        .facts()
                                        .path("safe")
                                        .asBoolean(false),
                        "须核实安全交回");
                f.status = "CANCELLED";
                f.closed = now;
            }
            case "authorize" -> check(closed(f), "请先办理关闭或取消");
            case "trial", "trial-result" -> {
                var trial =
                        checks.proof(f, f.id, action.equals("trial") ? "TRIAL" : "TRIAL_RESULT");
                var facts = trial.facts();
                check(
                        authorized(f)
                                && locks(f).isEmpty()
                                && s.sharing(p).stream()
                                        .allMatch(v -> authorized(v) && locks(v).isEmpty())
                                && p.scope().equals(facts.path("scope").asText())
                                && facts.path("authorized").asBoolean(false)
                                && (action.equals("trial")
                                        || trial.from().isAfter(last(f, "trial", null).at())
                                                && c.note().equals(facts.path("result").asText())
                                                && facts.path("completed").asBoolean(false)),
                        "请单独核实试车范围、授权和实际结果");
            }
            case "release" -> {
                var lock = last(f, "lock", t);
                check(
                        releasable(
                                        authorized(f),
                                        locks(f),
                                        s.sharing(p).stream()
                                                .allMatch(v -> authorized(v) && locks(v).isEmpty()))
                                && lock.input().lockNo().equals(c.lockNo())
                                && lock.input().tagNo().equals(c.tagNo()),
                        "未授权、锁牌不符或共用隔离仍在占用");
            }
            case "released" ->
                    check(
                            actual(f)
                                    && checks.links(f, false).stream()
                                            .allMatch(v -> v.state().equals("CLOSED"))
                                    && (!done(f, "trial", null) || done(f, "trial-result", null)),
                            "尚有未结专业单据、隔离点或试车记录");
            case "backup" -> {
                check(
                        !s.enabled()
                                && checks.proof(f, f.id, "BACKUP")
                                        .facts()
                                        .path("approved")
                                        .asBoolean(false),
                        "缺少备用预案核准");
                f.status = "BACKUP";
            }
            case "external", "exempt", "external-close" ->
                    verifyExternal(f, work, "external-close".equals(action));
            case "reconcile" -> {
                var proof = checks.proof(f, f.id, "RECONCILE");
                var facts = proof.facts();
                check(
                        facts.path("version").asInt(-1) == f.version
                                && facts.path("number").asText().equals(f.number)
                                && facts.path("status").asText().equals(f.status)
                                && facts.path("linked").asBoolean(false)
                                && facts.path("timesChecked").asBoolean(false),
                        "切换前后状态、时间、关联原件不一致");
                if ("ACTIVE".equals(f.status)) pause(f, now);
                if (!"INTERNAL".equals(p.mode()) && facts.path("finished").asBoolean(false)) {
                    verifyExternal(f, work, true);
                }
                f.frozen = false;
            }
            default -> throw denied();
        }
    }

    public void act(
            PermitFile f,
            WorkSite work,
            String action,
            PermitCommand cmd,
            CurrentUser u,
            boolean enabled) {
        var c = cmd.input();
        check(acceptVersion(action, c.version(), f.version), "当前版本已变化");
        check(
                filled(c.note())
                        && c.note().length() <= NOTE_LENGTH
                        && c.observed() != null
                        && ("stop".equals(action) || !c.observed().isAfter(s.now())),
                "须填写事实和记录时间");
        if ("stop".equals(action)) {
            if (!actions.stoppable(f, u) || filled(c.target())) throw denied();
            update(f, work, action, c, u);
            s.save(
                    f,
                    new PermitLog(
                            c.operation(),
                            action,
                            u.id(),
                            u.personId(),
                            null,
                            s.now(),
                            null,
                            null,
                            c,
                            f.shift,
                            "STOP"),
                    s.tree(c),
                    u);
            return;
        }
        var option =
                actions.choices(f, u, enabled).stream()
                        .filter(
                                a ->
                                        action.equals(a.action())
                                                && (action.equals("tool-in")
                                                        || a.target()
                                                                .equals(
                                                                        Objects.toString(
                                                                                c.target(), ""))))
                        .findFirst()
                        .orElseThrow(PermitStore::denied);
        var authority = actions.auth(f, action, c.target()).orElseThrow(PermitStore::denied);
        if (Set.of(
                        "issue",
                        "start",
                        "resume",
                        "submit",
                        "handover",
                        "guard",
                        "enter",
                        "tool-in",
                        "apply",
                        "external",
                        "exempt")
                .contains(action))
            check(
                    Set.of("PREPARING", "SUSPENDED", "IN_PROGRESS").contains(work.status()),
                    "原工单已离开作业阶段");
        check(option.clauses().equals(c.clauses()), "请逐条核实责任条款");
        if (!FINISHED.contains(f.status)
                && !Set.of(
                                "clear",
                                "cancel",
                                "return",
                                "accept",
                                "close",
                                "reject",
                                "unfinished",
                                "exit",
                                "tool-out",
                                "unlock",
                                "reconcile",
                                "external-close",
                                "blind-party",
                                "blind-owner")
                        .contains(action)) check(s.now().isBefore(f.deadline), "已到期，须重新办票");
        var before = s.tree(f);
        update(f, work, action, c, u);
        var purpose = purpose(action, option.witness());
        var position = checks.proof(f, u.deviceId(), "POSITION");
        var snapshot =
                signing.prepare(
                        f.id,
                        purpose,
                        List.of(
                                before,
                                action,
                                c,
                                authority.id(),
                                position.id(),
                                f.status,
                                f.readings,
                                Objects.toString(f.basis, ""),
                                f.policyVersion));
        UUID signature, field = null;
        if (option.witness()) {
            field = actions.participant(f, action, c.target());
            var v = actions.member(f, field);
            check(
                    c.pass() != null
                            && c.passVersion() != null
                            && c.matched()
                            && filled(cmd.code())
                            && c.image() != null
                            && c.ink() != null,
                    "请本人扫证、核对照片后现场手写");
            signature =
                    admission.signPermit(
                            cmd.code(),
                            c.pass(),
                            c.passVersion(),
                            field,
                            v.company(),
                            f.location,
                            f.id,
                            c.image(),
                            c.ink());
        } else signature = signing.employee(f.id, purpose, cmd.pin());
        var result =
                switch (action) {
                    case "verify", "review-release", "patrol" -> c.outcome();
                    case "gas" -> f.readings.getLast().valid() ? "PASS" : "FAIL";
                    default -> "PASS";
                };
        if (Set.of("issue", "start", "resume", "submit", "external", "exempt").contains(action)) {
            check(
                    s.now().isBefore(f.deadline) && s.now().isBefore(position.until()),
                    "签署时已超过现场核定期限");
            if ("ACTIVE".equals(f.status))
                check(current(f.started, s.now(), f.shiftEnd), "签署时已过当班期限");
            if ("INTERNAL".equals(f.plan.mode())) checks.gas(f, false);
            if ("ACTIVE".equals(f.status) && "INTERNAL".equals(f.plan.mode()))
                check(guarded(f, s.now()), "监护记录已超时");
        }
        check(
                signature != null
                        && siteUnchanged(f, u, position)
                        && actions.auth(f, action, c.target())
                                .filter(p -> p.id().equals(authority.id()))
                                .isPresent(),
                "签名未完成或授权发生变化");
        s.save(
                f,
                new PermitLog(
                        c.operation(),
                        action,
                        u.id(),
                        u.personId(),
                        field,
                        s.now(),
                        signature,
                        authority.id(),
                        c,
                        f.shift,
                        result),
                snapshot,
                u);
    }

    private boolean siteUnchanged(PermitFile f, CurrentUser u, SiteEvidenceApi.Proof position) {
        return s.now().isBefore(position.until())
                && checks.proof(f, u.deviceId(), "POSITION").id().equals(position.id());
    }
}
