package com.plant.eam.maint.app;

import static com.plant.eam.maint.app.WorkOrderService.*;

import com.plant.eam.maint.api.*;
import com.plant.eam.maint.api.WorkOrderApi.*;
import com.plant.eam.maint.spi.RepairSource;
import java.time.*;
import java.util.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

@Component
class WorkOrigins {
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final ObjectProvider<RepairSource> source;
    private final ApplicationEventPublisher events;

    WorkOrigins(
            JdbcTemplate db,
            ObjectMapper json,
            ObjectProvider<RepairSource> source,
            ApplicationEventPublisher events) {
        this.db = db;
        this.json = json;
        this.source = source;
        this.events = events;
    }

    Optional<Source> origin(UUID order) {
        return db
                .query(
                        "select confirmed from maint.wo_source_draft where wo_id=?",
                        (r, n) -> json.readValue(r.getString(1), Source.class),
                        order)
                .stream()
                .findFirst();
    }

    boolean visible(UUID anomaly) {
        var provider = source.getIfUnique();
        return provider != null && provider.visible(anomaly);
    }

    void require(State state) {
        origin(state.id()).ifPresent(o -> source.getObject().requireCurrent(o, state.id()));
    }

    void changed(UUID order, int version, String action) {
        db.query(
                """
            select r.hazard_id,a.to_state,a.acted_at from maint.wo_rectification r
            join maint.wo_action a on a.wo_id=r.wo_id where r.wo_id=? and a.version=?
            """,
                r -> {
                    events.publishEvent(
                            new RectificationApi.Transition(
                                    r.getObject(1, UUID.class),
                                    order,
                                    version,
                                    r.getString(2),
                                    r.getObject(3, OffsetDateTime.class)));
                },
                order,
                version);
        db.query(
                """
            select w.equipment_id,w.status,a.acted_at from maint.work_order w join maint.wo_maintenance m on m.wo_id=w.id
                join maint.wo_action a on a.wo_id=w.id and a.version=w.version
            where w.id=? and w.version=?
            """,
                r -> {
                    events.publishEvent(
                            new MaintenanceOrderApi.Progress(
                                    order,
                                    r.getObject(1, UUID.class),
                                    r.getString(2),
                                    r.getObject(3, OffsetDateTime.class),
                                    version));
                },
                order,
                version);
        var rows =
                db.query(
                        """
                select d.anomaly_id,d.branch_id,w.equipment_id,w.doc_no,w.status,a.acted_at
                from maint.wo_source_draft d join maint.work_order w on w.id=d.wo_id
                join maint.wo_action a on a.wo_id=w.id and a.version=w.version and a.to_state=w.status
                where w.id=? and w.version=?
                """,
                        (r, n) ->
                                new WorkOrderProgress(
                                        r.getObject(1, UUID.class),
                                        r.getObject(2, UUID.class),
                                        order,
                                        r.getObject(3, UUID.class),
                                        r.getString(4),
                                        version,
                                        r.getString(5),
                                        r.getObject(6, OffsetDateTime.class)),
                        order,
                        version);
        for (var event : rows) {
            if ("submit".equals(action))
                source.getObject()
                        .submitted(
                                origin(order).orElseThrow(),
                                new Result(order, event.docNo(), version, event.status()));
            events.publishEvent(event);
        }
    }
}
