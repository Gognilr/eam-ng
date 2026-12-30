package com.plant.eam.inspection.app;

import static com.plant.eam.inspection.api.AnomalyModel.*;
import static com.plant.eam.inspection.api.InspectionModel.*;
import static com.plant.eam.inspection.app.AnomalyStore.*;
import static com.plant.eam.inspection.app.InspectionAccess.*;

import com.plant.eam.common.api.BizException;
import com.plant.eam.common.module.SyncExecutionContext;
import com.plant.eam.common.security.*;
import com.plant.eam.config.api.DictionaryApi;
import com.plant.eam.inspection.app.AnomalyIntake.*;
import com.plant.eam.inspection.domain.AnomalyRules;
import com.plant.eam.inspection.domain.ExecutionRules.Photo;
import java.time.OffsetDateTime;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@NoDataScope(reason = "按实际人员及原始提交号重核异常三维范围和关联对象，写前及提交前复查")
public class AnomalyCommandService {
    private final InspectionAccess access;
    private final AnomalyAccess visibility;
    private final AnomalyStore store;
    private final AnomalyRepair repair;
    private final AnomalyIntake intake;
    private final AnomalyPhotos photos;
    private final InspectionPhotos mobile;
    private final InspectionReceipts receipts;
    private final FieldAccess field;
    private final CheckItemStore items;
    private final DictionaryApi dictionaries;

    AnomalyCommandService(
            InspectionAccess access,
            AnomalyAccess visibility,
            AnomalyStore store,
            AnomalyIntake intake,
            AnomalyPhotos photos,
            InspectionPhotos mobile,
            InspectionReceipts receipts,
            FieldAccess field,
            CheckItemStore items,
            DictionaryApi dictionaries,
            AnomalyRepair repair) {
        this.repair = repair;
        this.access = access;
        this.visibility = visibility;
        this.store = store;
        this.intake = intake;
        this.photos = photos;
        this.mobile = mobile;
        this.receipts = receipts;
        this.field = field;
        this.items = items;
        this.dictionaries = dictionaries;
    }

    record Input(
            UUID key,
            UUID id,
            String action,
            AnomalyReport report,
            AnomalyHandling handle,
            OffsetDateTime deviceTime,
            boolean suspect,
            SyncExecutionContext context) {
        String permission() {
            return report != null ? REPORT : HANDLE;
        }

        boolean mobile() {
            return context != null;
        }

        List<AnomalyPhoto> photos() {
            return report != null ? report.photos() : handle.photos();
        }
    }

    private UserPrincipal actor(Input in) {
        var user = access.require(in.permission());
        if (user.personId() == null
                || (in.mobile() ? field.verified(in.context()) != user : user.deviceId() != null))
            throw denied();
        return user;
    }

    private void requireReport(AnomalyReport r) {
        if (r.equipmentId() == null && (r.locationId() == null || r.level() != Severity.URGENT)
                || r.checkItemId() == null && (r.itemVersion() != null || r.pointCode() != null)
                || r.checkItemId() != null && (r.equipmentId() == null || r.itemVersion() == null))
            throw bad();
        if (r.equipmentId() != null && !access.checker.canRead(EQUIP, r.equipmentId())
                || r.locationId() != null
                        && !access.checker.canRead("ASSET_LOCATION", r.locationId()))
            throw missing();
    }

    private boolean alreadyApplied(Input in, UserPrincipal user) {
        if (!in.mobile()) return false;
        var old =
                store.db.queryForList(
                        """
                select result_id from inspection.write_receipt where actor_id=? and device_id=? and request_key=?
                """,
                        UUID.class,
                        user.userId(),
                        user.deviceId(),
                        in.key());
        if (old.isEmpty()) return false;
        visibility.require(store.get(old.getFirst(), false), true);
        return true;
    }

    // P4 对重复操作重问原人原机和对象权限，不要求当前版本仍能执行原动作。
    void scope(Input in) {
        var user = actor(in);
        if (in.report() != null) {
            var r = in.report();
            requireReport(r);
            if (!Objects.equals(
                    in.id(), r.equipmentId() == null ? r.locationId() : r.equipmentId()))
                throw missing();
            if (!alreadyApplied(in, user)) {
                if (r.equipmentId() != null) {
                    var e = access.equipment.get(r.equipmentId());
                    if (e.ownerOrgId() == null
                            || !visibility.target(
                                    null,
                                    new Target(
                                            e.id(),
                                            e.locationId(),
                                            e.unitId(),
                                            e.ownerOrgId(),
                                            e.specialtyCode(),
                                            e.domainCode()),
                                    true)) throw missing();
                } else {
                    var loc = access.locks.lockLocation(r.locationId());
                    if (loc.effectiveOwnerOrgId() == null
                            || !visibility.target(
                                    null,
                                    new Target(
                                            null,
                                            loc.id(),
                                            loc.unitId(),
                                            loc.effectiveOwnerOrgId(),
                                            null,
                                            null),
                                    true)) throw missing();
                }
            }
        } else visibility.require(store.get(in.id(), false), true);
        if (actor(in) != user) throw denied();
    }

    private CheckItem item(AnomalyReport r) {
        if (r.checkItemId() == null) return null;
        if (store.db
                .queryForList(
                        """
                select id from inspection.equip_check_item where equipment_id=? and id=? and enabled for share
                """,
                        UUID.class,
                        r.equipmentId(),
                        r.checkItemId())
                .isEmpty()) throw missing();
        var item = CheckItemStore.get(items.local(r.equipmentId()), r.checkItemId());
        if (item.version() != r.itemVersion()) throw changed();
        var points = item.item().points();
        if (r.pointCode() == null
                ? !points.isEmpty()
                : points.stream().noneMatch(p -> p.code().equals(r.pointCode()))) throw missing();
        return item;
    }

    private Severity severity(AnomalyReport r, CheckItem item) {
        if (r.phenomenonCode() == null) return r.level();
        var ref = dictionaries.requireEnabledForReference("INSP_PHENOMENON", r.phenomenonCode());
        Object level = ref.extra().get("defaultLevel");
        if (item != null && !item.item().phenomena().isEmpty()) {
            var selected =
                    item.item().phenomena().stream()
                            .filter(p -> p.code().equals(r.phenomenonCode()))
                            .findFirst()
                            .orElseThrow(InspectionAccess::bad);
            if (selected.level() != null) level = selected.level();
        }
        if (level == null) throw bad();
        try {
            if (r.level().compareTo(Severity.valueOf(level.toString())) < 0) throw bad();
        } catch (IllegalArgumentException invalid) {
            throw bad();
        }
        return r.level();
    }

    private Prepared report(Input in, Origin by, List<UUID> ids) {
        var r = in.report();
        requireReport(r);
        store.serialize(r.equipmentId());
        Target target;
        UUID cls = null;
        String criticality = null;
        if (r.equipmentId() != null) {
            var e = access.locks.lockEquipment(r.equipmentId());
            if (e.ownerOrgId() == null
                    || r.locationId() != null && !r.locationId().equals(e.locationId()))
                throw missing();
            target =
                    new Target(
                            e.id(),
                            e.locationId(),
                            e.unitId(),
                            e.ownerOrgId(),
                            e.specialtyCode(),
                            e.domainCode());
            cls = e.classId();
            criticality = e.criticality();
        } else {
            var loc = access.locks.lockLocation(r.locationId());
            if (!"ACTIVE".equals(loc.status()) || loc.effectiveOwnerOrgId() == null)
                throw missing();
            target =
                    new Target(null, loc.id(), loc.unitId(), loc.effectiveOwnerOrgId(), null, null);
        }
        if (!visibility.target(null, target, true)) throw missing();
        var item = item(r);
        var level = severity(r, item);
        return intake.prepare(
                new Finding(
                        target,
                        cls,
                        criticality,
                        item,
                        r.pointCode(),
                        level,
                        level == Severity.URGENT ? "URGENT_BUTTON" : "MANUAL",
                        in.mobile() ? "APP" : "WEB",
                        r.phenomenonCode(),
                        r.description(),
                        null,
                        ids,
                        by,
                        null,
                        null,
                        null,
                        null));
    }

    private record Plan(
            Input input,
            UserPrincipal user,
            Origin by,
            List<UUID> photos,
            InspectionReceipts.Request request,
            Prepared report,
            State old,
            String next) {}

    private Plan prepare(Input in) {
        var user = actor(in);
        var request =
                receipts.request(
                        in.key(),
                        user,
                        "anomaly." + in.action(),
                        in.id(),
                        in.report(),
                        in.handle(),
                        in.deviceTime());
        var now = access.now();
        var time =
                in.mobile()
                        ? ExecutionStore.micros(in.deviceTime())
                        : in.report() != null && in.report().foundAt() != null
                                ? ExecutionStore.micros(in.report().foundAt())
                                : now;
        if (!in.mobile() && time.isAfter(now)) throw bad();
        var by =
                new Origin(
                        user.userId(),
                        user.personId(),
                        user.deviceId(),
                        in.key(),
                        time,
                        now,
                        in.suspect());
        if (request.replay() != null) {
            var old = store.get(request.replay().id(), true);
            visibility.require(old, true);
            if ("to-repair".equals(in.action()) && !repair.allowed(old)) throw missing();
            return new Plan(in, user, by, List.of(), request, null, old, null);
        }
        var ids = in.photos().stream().map(AnomalyPhoto::fileId).toList();
        if (new HashSet<>(ids).size() != ids.size()) throw bad();
        if (in.mobile())
            mobile.verify(
                    in.photos().stream()
                            .map(p -> new Photo(p.fileId(), p.sha256().toLowerCase(Locale.ROOT)))
                            .toList());
        else if (in.photos().stream().anyMatch(p -> p.sha256() != null)) throw bad();
        if (in.report() != null)
            return new Plan(in, user, by, ids, request, report(in, by, ids), null, null);
        if (!access.checker.canRead(DOC, in.id())) throw missing();
        var s = store.get(in.id(), true);
        visibility.require(s, true);
        if (in.handle().version() != s.version()) throw changed();
        if ("to-repair".equals(in.action())
                ? !repair.offer(s)
                : !AnomalyRules.actions(s.status(), s.dual(), s.requested()).contains(in.action()))
            throw AnomalyRules.stage();
        if (s.dual() && "to-repair".equals(in.action())) {
            if (in.handle().observeUntil() != null) throw bad();
            return new Plan(in, user, by, ids, request, null, s, s.status());
        }
        var next =
                AnomalyRules.transition(
                        s.status(),
                        in.action(),
                        in.handle().comment(),
                        !ids.isEmpty(),
                        in.handle().observeUntil(),
                        now);
        return new Plan(in, user, by, ids, request, null, s, next);
    }

    private AnomalyReceipt handle(Plan plan) {
        var s = plan.old();
        var b = plan.by();
        var in = plan.input();
        var h = in.handle();
        String mode =
                switch (in.action()) {
                    case "to-repair" -> s.dual() ? "DUAL" : "REPAIR";
                    case "observe", "recheck-ok" -> "OBSERVE";
                    case "onsite-fixed" -> "ONSITE";
                    case "invalidate" -> "INVALID";
                    default -> throw bad();
                };
        if ("to-repair".equals(in.action())) {
            if (!s.dual()) store.request(s.id(), s.occurrence(), "WO", "TO_REPAIR", b);
        } else store.retireUnsent(s.id());
        boolean terminal = Set.of("CLOSED", "INVALID").contains(plan.next());
        written(
                store.db.update(
                        """
                update inspection.anomaly set status=?,version=version+1,updated_at=?,updated_by=?,handling_mode=?,
                  handled_by=?,handled_at=?,handle_comment=?,observed_at=?,observe_until=?,due_notified=false,closed_at=?
                where id=? and version=? and status=?
                """,
                        plan.next(),
                        b.received(),
                        b.user(),
                        mode,
                        b.person(),
                        b.received(),
                        h.comment(),
                        h.observeUntil() == null ? null : b.received(),
                        h.observeUntil(),
                        terminal ? b.received() : null,
                        s.id(),
                        s.version(),
                        s.status()));
        store.history(
                s.id(),
                s.version() + 1,
                in.action(),
                s.status(),
                plan.next(),
                b,
                h.comment(),
                h.observeUntil(),
                plan.photos(),
                s.occurrence());
        access.record(
                "anomaly." + in.action(),
                DOC,
                s.id(),
                plan.user(),
                Map.of("from", s.status(), "to", plan.next(), "version", s.version() + 1));
        if ("to-repair".equals(in.action())) repair.confirm(s.id());
        return new AnomalyReceipt(s.id(), store.get(s.id(), false).version(), b.received(), false);
    }

    private AnomalyReceipt commit(Plan plan) {
        var replay = plan.request().replay();
        var result =
                replay != null
                        ? new AnomalyReceipt(replay.id(), replay.version(), replay.at(), true)
                        : plan.report() != null ? intake.accept(plan.report()) : handle(plan);
        if (replay == null) {
            if (plan.report() == null)
                photos.bind(plan.user().userId(), result.id(), plan.photos());
            receipts.finish(plan.request(), result.id(), result.version(), result.receivedAt());
        }
        access.guard(
                plan.user(),
                plan.input().permission(),
                () -> {
                    if (actor(plan.input()) != plan.user()) throw denied();
                    visibility.require(store.get(result.id(), false), true);
                });
        return result;
    }

    @Transactional
    public AnomalyReceipt report(UUID key, AnomalyReport report) {
        return commit(prepare(new Input(key, null, "report", report, null, null, false, null)));
    }

    @Transactional
    public AnomalyReceipt handle(UUID key, UUID id, String action, AnomalyHandling handle) {
        return commit(prepare(new Input(key, id, action, null, handle, null, false, null)));
    }

    AnomalyReceipt mobile(Input in) {
        // 所有可确定的拒绝在写业务数据之前返回。首次写入后异常交 P4 整笔回滚。
        Plan plan;
        try {
            scope(in);
            plan = prepare(in);
        } catch (BizException invalid) {
            throw new Refused(invalid);
        }
        return commit(plan);
    }

    static final class Refused extends RuntimeException {
        final BizException failure;

        Refused(BizException failure) {
            this.failure = failure;
        }
    }
}
