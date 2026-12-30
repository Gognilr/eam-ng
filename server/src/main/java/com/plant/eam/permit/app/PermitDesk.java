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
public class PermitDesk {
    private final PermitStore s;
    private final WorkSiteApi orders;
    private final EquipmentApi assets;
    private final OrgQueryApi org;
    private final EnergyApi energy;
    private final PermitChecks checks;
    private final PermitActions actions;
    private final PermitFlow flow;
    private final ProjectAdmissionApi admission;
    private final PermitSigning signing;

    public PermitDesk(
            PermitStore s,
            WorkSiteApi orders,
            EquipmentApi assets,
            OrgQueryApi org,
            EnergyApi energy,
            PermitChecks checks,
            PermitActions actions,
            PermitFlow flow,
            ProjectAdmissionApi admission,
            PermitSigning signing) {
        this.s = s;
        this.orders = orders;
        this.assets = assets;
        this.org = org;
        this.energy = energy;
        this.checks = checks;
        this.actions = actions;
        this.flow = flow;
        this.admission = admission;
        this.signing = signing;
    }

    private List<String> createActions(CurrentUser u, boolean enabled) {
        var v = new ArrayList<String>();
        if (s.hasRight(u, "permit:apply") && enabled) v.add("INTERNAL");
        if (s.hasRight(u, "permit:external")) {
            if (!enabled) v.add("EXTERNAL");
            v.add("EXEMPT");
        }
        return v;
    }

    public PermitDeskView list() {
        var u = s.view();
        boolean enabled = s.enabled();
        var rows =
                s.visible().stream()
                        .map(
                                f ->
                                        new PermitRow(
                                                f.id,
                                                f.number,
                                                f.plan.task(),
                                                effective(f),
                                                f.tier,
                                                f.plan.mode(),
                                                f.plan.order(),
                                                f.deadline,
                                                f.frozen,
                                                f.parts.stream().map(Part::type).toList()))
                        .toList();
        return new PermitDeskView(enabled, rows, createActions(u, enabled), s.now());
    }

    private String effective(PermitFile f) {
        if (FINISHED.contains(f.status) || Set.of("RETURNING", "ACCEPTED").contains(f.status))
            return f.status;
        if (!s.now().isBefore(f.deadline)) return "EXPIRED";
        if ("ACTIVE".equals(f.status)
                && ("INTERNAL".equals(f.plan.mode())
                        ? overdue(f, s.now())
                        : !current(f.started, s.now(), f.shiftEnd))) return "PAUSED";
        return f.status;
    }

    public PermitPolicy policy() {
        s.view();
        return s.policy();
    }

    public PermitView detail(UUID id) {
        var u = s.view();
        boolean enabled = s.enabled();
        var f = s.load(id, false);
        var messages = new ArrayList<String>();
        if (f.frozen && "ACTIVE".equals(f.status)) f.status = "PAUSED";
        if (f.frozen) messages.add("切换后待逐票核实，禁止开工");
        if (!enabled) messages.add("许可停用，仅核对外部原票和历史");
        if (!f.radiation.isEmpty()) messages.add("附近有放射源，须专业岗核定范围和防护");
        if (f.readings.stream().anyMatch(v -> !v.valid()) && "PAUSED".equals(f.status))
            messages.add("检测不合格或仪器失效，立即停工撤离");
        if ("ACTIVE".equals(f.status) && !"ACTIVE".equals(effective(f)))
            messages.add("当班、在岗或检测超时，立即停工");
        if (!s.now().isBefore(f.deadline)) messages.add("已达原票时限，禁止继续作业");
        var links =
                f.plan.documents().stream()
                        .map(energy::visible)
                        .flatMap(Optional::stream)
                        .filter(
                                v ->
                                        v.equipment.equals(f.equipment)
                                                && v.location.equals(f.location))
                        .map(
                                v ->
                                        new PermitLink(
                                                v.id,
                                                v.number,
                                                v.plan.kind(),
                                                v.status,
                                                v.plan.due()))
                        .toList();
        if (links.size() != f.plan.documents().size()) messages.add("关联专业原件未全部可见，办理时须重新核对");
        var choices = actions.choices(f, u, enabled);
        if (!effective(f).equals(f.status))
            choices =
                    choices.stream()
                            .filter(
                                    v ->
                                            Set.of(
                                                            "stop",
                                                            "exit",
                                                            "tool-out",
                                                            "clear",
                                                            "cancel",
                                                            "external-close",
                                                            "reconcile")
                                                    .contains(v.action()))
                            .toList();
        f.status = effective(f);
        return new PermitView(
                f, links, choices, List.copyOf(messages), s.now(), "EAM1:PERMIT:" + f.id, qr(f.id));
    }

    public PermitView create(PermitCreate c) {
        var u = s.view();
        boolean enabled = s.enabled();
        check(c.operation() != null && c.plan() != null && c.plan().order() != null, "请先选工单");
        if (!createActions(u, enabled).contains(c.plan().mode())) throw denied();
        var work = orders.lock(c.plan().order());
        energy.serialize();
        var old = s.replay(c.operation(), "create", c);
        if (old != null) return detail(old);
        check(
                Set.of("PREPARING", "SUSPENDED", "IN_PROGRESS").contains(work.status()),
                "工单状态不允许新申请");
        if (c.plan().previous() != null) {
            var previous = s.load(c.plan().previous(), false);
            check(
                    previous.plan.order().equals(work.order())
                            && (closed(previous) || "EXPIRED".equals(effective(previous))),
                    "原票未退回、取消或到期");
        }
        var e = assets.get(work.equipment());
        var f = checks.draft(c.plan(), work, e, u);
        var unit = org.unit(f.owner);
        check("ACTIVE".equals(unit.status()) && filled(unit.code()), "请核实属地编码");
        for (var link : checks.links(f, false)) f.deadline = earlier(f.deadline, link.due());
        check(
                s.now().isBefore(f.deadline) && f.plan.start().isBefore(f.deadline),
                "关联单据已过期或未覆盖计划开始时间");
        s.create(f, e, unit.code(), c);
        return detail(f.id);
    }

    public ProjectAdmissionApi.Identity inspect(UUID id, PermitScan scan) {
        var view = detail(id);
        var f = view.file();
        if (view.availableActions().stream()
                .noneMatch(
                        v ->
                                v.witness()
                                        && scan.person()
                                                .equals(
                                                        actions.participant(
                                                                f, v.action(), v.target()))))
            throw hidden();
        var who = actions.member(f, scan.person());
        var badge = admission.inspect(scan.code(), who.company(), f.location);
        if (!who.person().equals(badge.person())) throw hidden();
        return badge;
    }

    public PermitView act(UUID id, String action, PermitCommand cmd) {
        var u = s.view();
        boolean enabled = s.enabled();
        check(cmd.input() != null && cmd.input().operation() != null, "缺少操作号");
        var emergency = "stop".equals(action);
        var work = emergency ? null : orders.lock(s.order(id));
        energy.serialize();
        var f = s.load(id, true);
        var old = s.replay(cmd.input().operation(), action, cmd.input());
        if (old != null) {
            check(id.equals(old), "回执不属于该票");
            return emergency ? stopReceipt(f) : detail(id);
        }
        if (!action.equals("stop") && !effective(f).equals(f.status)) {
            if ("PAUSED".equals(effective(f))) PermitFlow.pause(f, s.now());
            else f.status = effective(f);
            if (!Set.of("exit", "tool-out", "clear", "cancel", "external-close", "reconcile")
                    .contains(action)) throw blocked("状态已变化，立即停工并重新读取");
        }
        flow.act(f, work, action, cmd, u, enabled);
        return emergency ? stopReceipt(f) : detail(id);
    }

    private PermitView stopReceipt(PermitFile f) {
        return new PermitView(
                f,
                List.of(),
                List.of(),
                List.of("叫停已记录，请先撤离，重新读取现场状态"),
                s.now(),
                "EAM1:PERMIT:" + f.id,
                qr(f.id));
    }

    public void scan() {
        var enabled = s.enabled();
        energy.serialize();
        for (var f : s.pending(enabled)) {
            var next = effective(f);
            if (next.equals(f.status)) continue;
            if ("PAUSED".equals(next)) PermitFlow.pause(f, s.now());
            else f.status = next;
            var op = s.next();
            var input =
                    new PermitInput(
                            op,
                            f.version,
                            "",
                            "时限或在岗检测超时",
                            "STOP",
                            null,
                            null,
                            null,
                            s.now(),
                            null,
                            List.of(),
                            null,
                            null,
                            null,
                            null,
                            false,
                            null);
            s.save(
                    f,
                    new PermitLog(
                            op, "timeout", null, null, null, s.now(), null, null, input, f.shift,
                            "STOP"),
                    s.tree(input),
                    null);
        }
    }

    private static String qr(UUID id) {
        try {
            var matrix =
                    new com.google.zxing.qrcode.QRCodeWriter()
                            .encode(
                                    "EAM1:PERMIT:" + id,
                                    com.google.zxing.BarcodeFormat.QR_CODE,
                                    192,
                                    192);
            var image =
                    new java.awt.image.BufferedImage(
                            192, 192, java.awt.image.BufferedImage.TYPE_BYTE_BINARY);
            for (int x = 0; x < image.getWidth(); x++)
                for (int y = 0; y < image.getHeight(); y++)
                    image.setRGB(x, y, matrix.get(x, y) ? 0 : 0xffffff);
            var bytes = new java.io.ByteArrayOutputStream();
            javax.imageio.ImageIO.write(image, "png", bytes);
            return Base64.getEncoder().encodeToString(bytes.toByteArray());
        } catch (java.io.IOException | com.google.zxing.WriterException e) {
            throw blocked("未生成公示码");
        }
    }
}
