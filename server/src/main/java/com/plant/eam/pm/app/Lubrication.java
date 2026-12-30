package com.plant.eam.pm.app;

import static com.plant.eam.pm.app.PmStore.*;
import static com.plant.eam.pm.domain.MaintenanceRules.*;

import com.plant.eam.approval.api.*;
import com.plant.eam.asset.api.*;
import com.plant.eam.audit.api.*;
import com.plant.eam.authz.api.*;
import com.plant.eam.common.*;
import com.plant.eam.common.security.*;
import com.plant.eam.config.api.*;
import com.plant.eam.file.api.FileApi;
import com.plant.eam.iam.api.*;
import com.plant.eam.inspection.api.MaintenanceInspectionApi;
import com.plant.eam.maint.api.*;
import com.plant.eam.notify.api.*;
import com.plant.eam.org.api.*;
import com.plant.eam.pm.api.PmModel.*;
import com.plant.eam.rule.api.*;
import com.plant.eam.schedule.api.*;
import jakarta.validation.constraints.*;
import java.time.*;
import java.util.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional
@NoDataScope(reason = "按当前任职、动作权限、所属范围与实物逐条核验，后台仅处理已绑定来源")
public class Lubrication implements com.plant.eam.file.spi.PrivateFileOwnerProvider {
    private static final int MAX_ATTACHMENT_COUNT = 20;

    private final PmStore s;
    private final JdbcTemplate db;
    private final DictionaryApi dict;
    private final MaintenanceInspectionApi points;
    private final AssetReferenceLockApi assets;
    private final OrgQueryApi org;
    private final MobileIdentityApi mobile;
    private final TerminalCapabilityApi nfc;
    private final ScheduleApi schedule;
    private final ObjectProvider<FileApi> files;

    public Lubrication(
            PmStore s,
            JdbcTemplate db,
            DictionaryApi dict,
            MaintenanceInspectionApi points,
            AssetReferenceLockApi assets,
            OrgQueryApi org,
            MobileIdentityApi mobile,
            TerminalCapabilityApi nfc,
            ScheduleApi schedule,
            ObjectProvider<FileApi> files) {
        this.s = s;
        this.db = db;
        this.dict = dict;
        this.points = points;
        this.assets = assets;
        this.org = org;
        this.mobile = mobile;
        this.nfc = nfc;
        this.schedule = schedule;
        this.files = files;
    }

    public Row oil(Oil oil) {
        var actor = s.require("lube:edit");
        dict.requireEnabledForReference("OIL_CATEGORY", oil.category());
        var row =
                s.add(
                        "OIL",
                        s.own(),
                        null,
                        oil.code(),
                        oil.grade(),
                        "ACTIVE",
                        oil,
                        null,
                        null,
                        null,
                        actor);
        s.guard(row, true);
        return row;
    }

    public Row point(Point cmd) {
        var actor = s.require("lube:edit");
        var e = assets.lockEquipment(cmd.equipment());
        var oil = s.get("OIL", cmd.oil(), false);
        var product = s.body(oil, Oil.class);
        check((cmd.org() == null) != (cmd.post() == null));
        check(
                cmd.org() != null
                        ? "ACTIVE".equals(org.unit(cmd.org()).status())
                        : org.activePost(cmd.post()));
        var tag = points.point(cmd.checkpoint(), e.ownerOrgId());
        var name = e.equipCode() + " · " + cmd.point();
        s.mutex("point/" + e.id() + "/" + cmd.point());
        for (var old : s.rows("POINT", null))
            if (e.id().equals(old.equipment()) && old.is("ACTIVE")) {
                var before = s.body(old, LubeSpecification.class);
                if (!cmd.point().equals(before.standard().point())) continue;
                s.guard(old, true);
                expect(
                        s.rows("DUE", old.id()).stream()
                                .allMatch(v -> v.is("DONE") || v.is("SKIPPED")));
                schedule.pause(before.refill(), "五定换版");
                schedule.pause(before.change(), "五定换版");
                s.state(old, "RETIRED", actor);
            }
        var row =
                s.add(
                        "POINT",
                        of(e),
                        oil.id(),
                        null,
                        name,
                        "ACTIVE",
                        new LubeSpecification(cmd, product, tag.version(), null, null),
                        null,
                        null,
                        null,
                        actor);
        s.guard(row, true);
        var standard =
                new LubeSpecification(
                        cmd,
                        product,
                        tag.version(),
                        bind(row, false, cmd.refillDate(), cmd.refillDays()),
                        bind(row, true, cmd.changeDate(), cmd.changeDays()));
        return s.save(row, "ACTIVE", standard, null, null, null, null, actor, "bind");
    }

    private UUID bind(Row row, boolean change, LocalDate first, int days) {
        return schedule.upsertRule(
                new RecurrenceRuleSpec(
                        oilType(change),
                        row.id(),
                        "EQUIPMENT",
                        row.equipment(),
                        "TIME",
                        "FLOATING",
                        days,
                        "DAY",
                        null,
                        null,
                        null,
                        null,
                        null,
                        first,
                        null,
                        false,
                        null,
                        true));
    }

    private CurrentUser terminal() {
        s.require("lube:execute");
        var user = s.user();
        if (user.deviceId() == null
                || !Set.of("EX_PAD", "EX_PHONE").contains(user.deviceKind())
                || !nfc.lockNfc()) throw denied();
        var t = mobile.currentTerminal();
        if (!user.deviceId().equals(t.deviceId())
                || !"ACTIVE".equals(t.status())
                || !t.deviceKind().equals(user.deviceKind())
                || !t.mode().equals(user.deviceMode())
                || !Set.of("QR_PIN", "CARD_PIN", "PASSWORD").contains(user.loginType())
                || !("SHARED".equals(t.mode()) && t.ownerOrgId() != null
                        || "PERSONAL".equals(t.mode())
                                && "EX_PHONE".equals(t.deviceKind())
                                && user.id().equals(t.ownerUserId()))) throw denied();
        return user;
    }

    private boolean responsible(CurrentUser user, Point p) {
        return p.org() != null
                ? "ACTIVE".equals(org.unit(p.org()).status())
                        && org.currentPostOrgUnitIds(user.personId()).contains(p.org())
                : org.activePost(p.post())
                        && org.currentPostIds(user.personId()).contains(p.post());
    }

    public record LubeWindow(List<LubeTask> items, List<String> abnormalCodes) {}

    public LubeWindow tasks() {
        var user = terminal();
        var result = new ArrayList<LubeTask>();
        var until = s.today().plusDays(s.parameter("lube.window-days"));
        for (var row : s.rows("DUE", null)) {
            if (!row.is("OPEN")
                    || row.start() == null
                    || row.start().isAfter(until)
                    || !s.visible(row, true)) continue;
            var d = s.body(row, Due.class);
            if (d.work() != null || d.request() != null) continue;
            var point = s.raw("POINT", row.parent(), false);
            var spec = s.body(point, LubeSpecification.class);
            var p = spec.standard();
            if (!point.is("ACTIVE") || !responsible(user, p) || !s.visible(point, false)) continue;
            var e = assets.lockEquipment(row.equipment());
            if (!of(e).equals(row.owner()) || e.usageBlocked() || !runnable(e.useStatus()))
                continue;
            var actions = new ArrayList<>(List.of("record"));
            if (!row.start().isAfter(s.today())
                    && s.has(user.id(), "deferral:apply")
                    && oilType(true).equals(d.type())) actions.add("defer");
            result.add(
                    new LubeTask(
                            row.id(),
                            row.version(),
                            e.equipCode() + " · " + e.name(),
                            p.point(),
                            d.type(),
                            row.original(),
                            row.start(),
                            p.oil(),
                            spec.oil().grade(),
                            spec.oil().unit(),
                            oilType(true).equals(d.type()) ? p.change() : p.refill(),
                            p.checkpoint(),
                            actions));
        }
        terminal();
        return new LubeWindow(
                result,
                dict.all().stream()
                        .filter(t -> "LUBE_ABNORMAL".equals(t.code()))
                        .flatMap(t -> t.items().stream())
                        .filter(DictionaryItemView::enabled)
                        .map(DictionaryItemView::code)
                        .toList());
    }

    public record LubeReceipt(UUID id, UUID task, UUID opId, OffsetDateTime recordedAt) {}

    public LubeReceipt record(UUID id, LubeInput input) {
        var user = terminal();
        s.mutex("record/" + input.opId());
        var row = s.get("DUE", id, true);
        var d = s.body(row, Due.class);
        if (d.work() != null) throw absent();
        var point = s.get("POINT", row.parent(), false);
        var spec = s.body(point, LubeSpecification.class);
        var p = spec.standard();
        var equipment = assets.lockEquipment(row.equipment());
        if (!responsible(user, p)
                || !of(equipment).equals(row.owner())
                || !p.equipment().equals(equipment.id())) throw absent();
        var prior = s.find("RECORD", id.toString());
        var at = input.capturedAt();
        check(
                at.toInstant().compareTo(s.now().toInstant()) <= 0
                        && !at.isBefore(row.created())
                        && input.oilId().equals(p.oil()));
        expect(
                points.verify(
                        p.checkpoint(),
                        spec.checkpointVersion(),
                        row.owner().org(),
                        input.nfc(),
                        at));
        // 原回执留实耗和标签版本，禁止把原始 UID 放入历史或通知。
        var photos = input.photos() == null ? List.<UUID>of() : input.photos();
        check(
                photos.size() <= MAX_ATTACHMENT_COUNT
                        && photos.stream().distinct().count() == photos.size());
        var fact =
                new OilUse(
                        id,
                        p.oil(),
                        spec.oil(),
                        p.point(),
                        d.type(),
                        input.quantity(),
                        at,
                        user.personId(),
                        user.deviceId(),
                        p.checkpoint(),
                        spec.checkpointVersion(),
                        input.abnormal(),
                        input.note(),
                        photos,
                        !at.atZoneSameInstant(ZONE).toLocalDate().isAfter(row.original()));
        if (prior.isPresent()) {
            var existing = prior.get();
            if (!user.id().equals(existing.author())) throw absent();
            expect(
                    !db.queryForList(
                                    """
                select subject from pm.receipt where op_id=? and actor=? and device_id=? and subject=? and request=?::jsonb
                """,
                                    UUID.class,
                                    input.opId(),
                                    user.id(),
                                    user.deviceId(),
                                    id,
                                    s.encode(Map.of("fact", fact, "version", input.version())))
                            .isEmpty());
            return new LubeReceipt(existing.id(), id, input.opId(), existing.created());
        }
        expect(
                !equipment.usageBlocked()
                        && runnable(equipment.useStatus())
                        && point.is("ACTIVE")
                        && row.is("OPEN")
                        && d.request() == null
                        && input.version() == row.version()
                        && !row.start()
                                .isAfter(s.today().plusDays(s.parameter("lube.window-days"))));
        if (input.abnormal() != null)
            dict.requireEnabledForReference("LUBE_ABNORMAL", input.abnormal());
        var record =
                s.add(
                        "RECORD",
                        row.owner(),
                        id,
                        id.toString(),
                        row.title(),
                        "DONE",
                        fact,
                        at.atZoneSameInstant(ZONE).toLocalDate(),
                        null,
                        null,
                        user.id());
        db.update(
                "insert into pm.receipt values(?,?,?,?,'LUBE',?::jsonb,?)",
                input.opId(),
                user.id(),
                user.deviceId(),
                id,
                s.encode(Map.of("fact", fact, "version", input.version())),
                s.now());
        for (var file : photos) {
            files.getObject().attachPrivate(file, "PM_RECORD", record.id(), "PHOTO");
            check(files.getObject().content(file, false).mimeType().startsWith("image/"));
        }
        schedule.markDone(d.scheduleId(), at.atZoneSameInstant(ZONE).toOffsetDateTime(), null);
        s.move(row, "DONE", null, record.id(), user.id(), "record");
        terminal();
        return new LubeReceipt(record.id(), id, input.opId(), record.created());
    }

    public String docType() {
        return "PM_RECORD";
    }

    public boolean canAccess(UUID user, UUID id) {
        var row = s.raw("RECORD", id, false);
        return s.actor().equals(user)
                && s.visible(row, false)
                && (s.has(user, "lube:view")
                        || s.has(user, "lube:execute")
                                && user.equals(row.author())
                                && s.body(row, OilUse.class)
                                        .terminal()
                                        .equals(terminal().deviceId()));
    }
}
