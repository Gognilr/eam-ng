package com.plant.eam.inspection.app;

import static com.plant.eam.inspection.app.FieldDesk.SPECIAL;
import static com.plant.eam.inspection.app.InspectionAccess.written;

import com.plant.eam.common.security.NoDataScope;
import com.plant.eam.notify.api.*;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@NoDataScope(reason = "下发事务按原责任单位发送。调度复判未关闭且未完成的逾期子任务，逐单保留首次提醒。")
class SpecialReminders {
    private final AnomalyStore store;
    private final InspectionAccess access;
    private final NotifyApi notify;

    SpecialReminders(AnomalyStore store, InspectionAccess access, NotifyApi notify) {
        this.store = store;
        this.access = access;
        this.notify = notify;
    }

    void issued(UUID id, UUID org) {
        notify.publishEvent(
                new NotifyEventCommand(
                        store.ids.newId(),
                        "inspection.special.issued",
                        Map.of("ownerOrgId", org),
                        SPECIAL,
                        id));
    }

    List<UUID> due() {
        return store.db.queryForList(
                """
                select s.id from inspection.special_subtask s join inspection.special_check c on c.id=s.check_id
                join inspection.special_template t on t.id=c.template_id
                where c.closed_at is null and s.overdue_notified_at is null and c.due_at<?
                and jsonb_array_length(t.items)>(select count(*) from inspection.special_record where subtask_id=s.id)
                order by c.due_at,s.id
                """,
                UUID.class,
                access.now());
    }

    @Transactional
    public void overdue(UUID id) {
        var now = access.now();
        store.db.queryForList(
                "select id from inspection.special_subtask where id=? for update", UUID.class, id);
        var owners =
                store.db.queryForList(
                        """
                select s.org_id from inspection.special_subtask s join inspection.special_check c on c.id=s.check_id
                join inspection.special_template t on t.id=c.template_id
                where s.id=? and c.closed_at is null and s.overdue_notified_at is null and c.due_at<?
                and jsonb_array_length(t.items)>(select count(*) from inspection.special_record where subtask_id=s.id)
                for share of c
                """,
                        UUID.class,
                        id,
                        now);
        if (owners.isEmpty()) return;
        written(
                store.db.update(
                        """
                update inspection.special_subtask set overdue_notified_at=?,updated_at=?,updated_by=null,
                version=version+1 where id=? and overdue_notified_at is null
                """,
                        now,
                        now,
                        id));
        notify.publishEvent(
                new NotifyEventCommand(
                        store.ids.newId(),
                        "inspection.special.overdue",
                        Map.of("ownerOrgId", owners.getFirst()),
                        SPECIAL,
                        id));
        access.record("special.overdue", SPECIAL, id, null, Map.of("at", now));
    }
}
