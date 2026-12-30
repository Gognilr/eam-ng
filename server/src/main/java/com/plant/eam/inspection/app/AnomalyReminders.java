package com.plant.eam.inspection.app;

import static com.plant.eam.inspection.app.AnomalyStore.*;
import static com.plant.eam.inspection.app.InspectionAccess.written;
import static com.plant.eam.inspection.domain.InspectionWindows.ZONE;

import com.plant.eam.common.security.NoDataScope;
import com.plant.eam.inspection.api.AnomalyModel.AnomalyOverdue;
import com.plant.eam.notify.api.*;
import java.util.*;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@NoDataScope(reason = "B03 §11 调度只选已到期的待处置或观察单，逐单锁定、复判并按原属地派发")
class AnomalyReminders {
    private final AnomalyStore store;
    private final InspectionAccess access;
    private final NotifyApi notify;
    private final ApplicationEventPublisher events;

    AnomalyReminders(
            AnomalyStore store,
            InspectionAccess access,
            NotifyApi notify,
            ApplicationEventPublisher events) {
        this.store = store;
        this.access = access;
        this.notify = notify;
        this.events = events;
    }

    List<UUID> due(boolean observation) {
        return observation
                ? store.db.queryForList(
                        """
                select id from inspection.anomaly where status='OBSERVING' and not due_notified and observe_until<=?
                order by observe_until,id
                """,
                        UUID.class,
                        access.now())
                : store.db.queryForList(
                        """
                select id from inspection.anomaly where status='PENDING' and not escalated and handle_deadline<?
                order by handle_deadline,id
                """,
                        UUID.class,
                        access.now());
    }

    @Transactional
    public void remind(UUID key, boolean observation) {
        var s = store.get(key, true);
        var now = access.now();
        if (observation
                ? !"OBSERVING".equals(s.status()) || s.reminded() || s.until().isAfter(now)
                : !"PENDING".equals(s.status())
                        || s.escalated()
                        || s.deadline() == null
                        || !s.deadline().isBefore(now)) return;
        var name = observation ? "inspection.anomaly.observe-due" : AnomalyOverdue.TYPE;
        var vars = new LinkedHashMap<String, Object>();
        vars.put("ownerOrgId", s.target().owner());
        vars.put("level", s.level().name());
        if (observation) vars.put("dueDate", s.until().atZoneSameInstant(ZONE).toLocalDate());
        written(
                store.db.update(
                        """
                update inspection.anomaly set updated_at=?,updated_by=null,version=version+1,
                   due_notified=?,escalated=? where id=? and version=?
                """,
                        now,
                        observation || s.reminded(),
                        !observation || s.escalated(),
                        key,
                        s.version()));
        store.history(
                key,
                s.version() + 1,
                observation ? "OBSERVE_DUE" : "OVERDUE",
                s.status(),
                s.status(),
                Origin.system(now, now),
                null,
                s.until(),
                List.of(),
                s.occurrence());
        notify.publishEvent(new NotifyEventCommand(store.ids.newId(), name, vars, DOC, key));
        if (!observation) events.publishEvent(new AnomalyOverdue(key, s.deadline(), now));
        access.record(
                observation ? "anomaly.observe-due" : "anomaly.overdue",
                DOC,
                key,
                null,
                Map.of("version", s.version() + 1));
    }
}
