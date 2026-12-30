package com.plant.eam.inspection.app;

import static com.plant.eam.inspection.api.AnomalyModel.*;
import static com.plant.eam.inspection.api.InspectionModel.*;
import static com.plant.eam.inspection.app.AnomalyStore.*;
import static com.plant.eam.inspection.app.InspectionAccess.*;

import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.NoDataScope;
import com.plant.eam.config.api.NumberingApi;
import com.plant.eam.inspection.domain.InspectionErrors;
import com.plant.eam.notify.api.*;
import com.plant.eam.rule.api.*;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.*;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

/** 同一事务保存原件、处置依据、待接请求及通知。设备锁之前不创建单据或取号。 */
@Component
@NoDataScope(reason = "仅受控上报或已验证的原记录进入。自动发现沿用交点权限，不由终端指定属地和策略")
class AnomalyIntake {
    private static final String TYPE = "INSP_ANOMALY_POLICY";
    private final AnomalyStore store;
    private final InspectionAccess access;
    private final RuleEngine rules;
    private final NumberingApi numbers;
    private final NotifyApi notify;
    private final ApplicationEventPublisher events;
    private final AnomalyAccess visibility;
    private final AnomalyPhotos photos;
    private final AnomalyRepair repair;

    AnomalyIntake(
            AnomalyStore store,
            InspectionAccess access,
            RuleEngine rules,
            NumberingApi numbers,
            NotifyApi notify,
            ApplicationEventPublisher events,
            AnomalyAccess visibility,
            AnomalyPhotos photos,
            AnomalyRepair repair) {
        this.repair = repair;
        this.store = store;
        this.access = access;
        this.rules = rules;
        this.numbers = numbers;
        this.notify = notify;
        this.events = events;
        this.visibility = visibility;
        this.photos = photos;
    }

    record Finding(
            Target target,
            UUID classification,
            String criticality,
            CheckItem item,
            String point,
            Severity level,
            String source,
            String channel,
            String phenomenon,
            String description,
            String value,
            List<UUID> photos,
            Origin by,
            UUID record,
            UUID task,
            ResultLevel original,
            TrendEvidence trend) {
        UUID itemId() {
            return item == null ? null : item.id();
        }

        String name() {
            return item == null ? null : item.item().name();
        }

        boolean manual() {
            return record == null;
        }

        boolean urgent() {
            return "URGENT_BUTTON".equals(source);
        }
    }

    private AnomalyPolicy policy(Finding f) {
        var facts = new LinkedHashMap<String, Object>();
        facts.put("anomaly.level", f.level().name());
        facts.put("anomaly.source", f.source());
        facts.put("anomaly.ownerOrgId", f.target().owner());
        facts.put("equipment.classId", f.classification());
        facts.put("equipment.specialtyCode", f.target().specialty());
        facts.put("equipment.criticality", f.criticality());
        facts.put("item.type", f.item() == null ? null : f.item().item().itemType().name());
        var decision = rules.evaluate(TYPE, rules.pin(Set.of(TYPE)).get(TYPE), new Facts(facts));
        var out = decision.outputs();
        if (!(out.get("autoRepairDraft") instanceof Boolean draft)
                || !(out.get("requirePhoto") instanceof Boolean photo))
            throw new BizException(InspectionErrors.POLICY);
        Integer deadline = null;
        if (out.get("handleDeadlineMin") != null) {
            try {
                deadline = new BigDecimal(out.get("handleDeadlineMin").toString()).intValueExact();
            } catch (NumberFormatException | ArithmeticException invalid) {
                throw new BizException(InspectionErrors.POLICY);
            }
            if (deadline <= 0) throw new BizException(InspectionErrors.POLICY);
        }
        return new AnomalyPolicy(
                decision.versionId(),
                decision.matchedRowIds(),
                draft,
                deadline,
                photo,
                Objects.toString(out.get("defaultPriority"), null));
    }

    record Prepared(Finding finding, State old, AnomalyPolicy policy) {}

    Prepared prepare(Finding f) {
        store.serialize(f.target().equipment());
        var old = store.open(f.target().equipment(), f.itemId(), f.point());
        if (old != null) {
            if (!old.target().equals(f.target())) throw missing();
            if (f.manual()) visibility.require(old, true);
        }
        var p = policy(f);
        if (f.manual() && p.requirePhoto() && f.photos().isEmpty())
            throw new BizException(InspectionErrors.EVIDENCE);
        return new Prepared(f, old, p);
    }

    private static OffsetDateTime deadline(Origin by, AnomalyPolicy p) {
        return p.handleDeadlineMin() == null
                ? null
                : by.received().plusMinutes(p.handleDeadlineMin());
    }

    private void create(UUID key, UUID occurrence, Finding f, AnomalyPolicy p) {
        var t = f.target();
        var b = f.by();
        written(
                store.db.update(
                        """
                insert into inspection.anomaly(id,created_at,created_by,updated_at,updated_by,doc_no,
                    level,source,equipment_id,location_id,unit_id,owner_org_id,specialty_code,domain_code,
                    check_item_id,item_name,point_code,phenomenon_code,description,first_found_at,last_found_at,
                    latest_received_at,latest_occurrence_id,latest_value,latest_photo_ids,reporter_id,
                    handle_deadline,rule_versions,dual_branch)
                values(?,?,?,?,?,?, ?,?,?,?,?,?,?,?, ?,?,?,?,?,?,?, ?,?,?,cast(? as uuid[]),?, ?,cast(? as jsonb),?)
                """,
                        key,
                        b.received(),
                        b.user(),
                        b.received(),
                        b.user(),
                        numbers.next(DOC, Map.of()),
                        f.level().name(),
                        f.source(),
                        t.equipment(),
                        t.location(),
                        t.unit(),
                        t.owner(),
                        t.specialty(),
                        t.domain(),
                        f.itemId(),
                        f.name(),
                        f.point(),
                        f.phenomenon(),
                        f.description(),
                        b.at(),
                        b.at(),
                        b.received(),
                        occurrence,
                        f.value(),
                        f.photos().toArray(UUID[]::new),
                        b.person(),
                        deadline(b, p),
                        store.json.writeValueAsString(p),
                        f.urgent()));
    }

    private static boolean newer(State s, Origin b, UUID occurrence) {
        return b.at().isAfter(s.last())
                || b.at().isEqual(s.last())
                        && (b.received().isAfter(s.received())
                                || b.received().isEqual(s.received())
                                        && occurrence
                                                        .toString()
                                                        .compareTo(s.occurrence().toString())
                                                > 0);
    }

    private String merge(State s, UUID occurrence, Finding f, AnomalyPolicy p, boolean upgraded) {
        var b = f.by();
        boolean latest = newer(s, b, occurrence);
        boolean recheck =
                "OBSERVING".equals(s.status()) && !b.suspect() && b.at().isAfter(s.observed());
        String next =
                recheck || f.urgent() && "OBSERVING".equals(s.status()) ? "PENDING" : s.status();
        var level = upgraded ? f.level() : s.level();
        var due = s.deadline();
        if (recheck) due = deadline(b, p);
        else if (deadline(b, p) != null && (due == null || deadline(b, p).isBefore(due)))
            due = deadline(b, p);
        written(
                store.db.update(
                        """
                update inspection.anomaly set version=version+1,updated_at=?,updated_by=?,status=?,level=?,
                  first_found_at=least(first_found_at,?),last_found_at=greatest(last_found_at,?),
                  occurrence_count=occurrence_count+1,latest_received_at=?,latest_occurrence_id=?,
                  latest_value=?,latest_photo_ids=cast(? as uuid[]),handle_deadline=?,escalated=?,
                  rule_versions=cast(? as jsonb),dual_branch=dual_branch or ?,
                  observe_until=case when ?='OBSERVING' then observe_until end
                where id=? and version=?
                """,
                        b.received(),
                        b.user(),
                        next,
                        level.name(),
                        b.at(),
                        b.at(),
                        latest ? b.received() : s.received(),
                        latest ? occurrence : s.occurrence(),
                        latest ? f.value() : s.value(),
                        (latest ? f.photos() : s.photos()).toArray(UUID[]::new),
                        due,
                        !recheck && s.escalated(),
                        store.json.writeValueAsString(upgraded || recheck ? p : s.policy()),
                        f.urgent(),
                        next,
                        s.id(),
                        s.version()));
        return next;
    }

    private void append(UUID key, UUID occurrence, Finding f, AnomalyPolicy p) {
        var b = f.by();
        written(
                store.db.update(
                        """
                insert into inspection.anomaly_occurrence(id,anomaly_id,record_id,task_id,op_id,device_id,
                  channel,source,found_at,received_at,time_suspect,level,original_level,value,unit_code,item_version,
                  phenomenon_code,description,photo_ids,person_id,policy,trend)
                values(?,?,?,?,?,?, ?,?,?,?,?,?,?,?,?,?, ?,?,cast(? as uuid[]),?,cast(? as jsonb),cast(? as jsonb))
                """,
                        occurrence,
                        key,
                        f.record(),
                        f.task(),
                        b.op(),
                        b.device(),
                        f.channel(),
                        f.source(),
                        b.at(),
                        b.received(),
                        b.suspect(),
                        f.level().name(),
                        Objects.toString(f.original(), null),
                        f.value(),
                        f.item() == null ? null : f.item().item().unitCode(),
                        f.item() == null ? null : f.item().version(),
                        f.phenomenon(),
                        f.description(),
                        f.photos().toArray(UUID[]::new),
                        b.person(),
                        store.json.writeValueAsString(p),
                        f.trend() == null ? null : store.json.writeValueAsString(f.trend())));
    }

    record UrgentSource(UUID key, UUID occurrence, UUID actor, String criticality)
            implements org.springframework.transaction.support.TransactionSynchronization {}

    AnomalyReceipt accept(Prepared prepared) {
        var f = prepared.finding();
        var p = prepared.policy();
        var s = prepared.old();
        var key = s == null ? store.ids.newId() : s.id();
        var occurrence = store.ids.newId();
        boolean upgraded = s != null && f.level().compareTo(s.level()) > 0;
        String next = "PENDING";
        if (s == null) create(key, occurrence, f, p);
        else next = merge(s, occurrence, f, p, upgraded);
        append(key, occurrence, f, p);
        var b = f.by();
        // 原记录沿用执行时绑定。手报在任何订阅方读取前按原人核对并绑定。
        if (f.manual()) photos.bind(b.user(), key, f.photos());
        int version = s == null ? 0 : s.version() + 1;
        boolean recheck = s != null && "OBSERVING".equals(s.status()) && "PENDING".equals(next);
        store.history(
                key,
                version,
                s == null ? "RAISED" : recheck ? "RECHECK_BAD" : "FOUND",
                s == null ? null : s.status(),
                next,
                b,
                null,
                null,
                List.of(),
                occurrence);
        boolean firstUrgent = f.urgent() && (s == null || !s.dual());
        if (firstUrgent) {
            store.request(key, occurrence, "WO", "EMERGENCY", b);
            store.request(key, occurrence, "HAZARD", "URGENT", b);
            repair.stage(key);
        } else if (p.autoRepairDraft()
                && (s == null || !s.dual())
                && "PENDING".equals(next)
                && (s == null || upgraded || recheck)) {
            store.request(key, occurrence, "WO", "DRAFT", b);
            repair.stage(key);
        }
        access.record(
                "anomaly.found",
                DOC,
                key,
                access.actor(),
                Map.of(
                        "occurrenceId",
                        occurrence,
                        "version",
                        version,
                        "level",
                        f.level(),
                        "source",
                        f.source()));
        var variables =
                Map.<String, Object>of("ownerOrgId", f.target().owner(), "level", f.level().name());
        if (s == null || upgraded || recheck)
            notify.publishEvent(
                    new NotifyEventCommand(occurrence, AnomalyRaised.TYPE, variables, DOC, key));
        if (s == null)
            events.publishEvent(
                    new AnomalyRaised(
                            key,
                            occurrence,
                            f.target().equipment(),
                            f.itemId(),
                            f.point(),
                            f.level(),
                            f.source(),
                            b.at()));
        if (firstUrgent) {
            notify.publishEvent(
                    new NotifyEventCommand(
                            store.ids.newId(), UrgentReported.TYPE, variables, DOC, key));
            org.springframework.transaction.support.TransactionSynchronizationManager
                    .registerSynchronization(
                            new UrgentSource(key, occurrence, b.user(), f.criticality()));
            events.publishEvent(
                    new UrgentReported(
                            key,
                            occurrence,
                            f.target().equipment(),
                            f.target().location(),
                            f.target().owner(),
                            f.phenomenon(),
                            f.description(),
                            f.photos(),
                            b.person(),
                            b.at(),
                            b.received()));
        }
        // 同事务内的双线接收方可以追加新的异常版本，回执返回实际已保存的版本。
        return new AnomalyReceipt(
                key, firstUrgent ? store.get(key, false).version() : version, b.received(), false);
    }
}
