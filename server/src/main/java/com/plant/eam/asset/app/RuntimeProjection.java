package com.plant.eam.asset.app;

import static com.plant.eam.asset.app.RunEventAccess.*;

import com.plant.eam.asset.api.*;
import com.plant.eam.asset.app.RunEventStore.Row;
import com.plant.eam.asset.domain.*;
import com.plant.eam.common.Ids;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.NoDataScope;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/** 同一父锁内维护启停冗余列和确实发生的使用状态变化。原手工、审批及其他来源的状态入口不变。 */
@Component
@NoDataScope(reason = "B01 §3.5：仅在实物命令持有设备 WRITE、行锁和版本时更新本实物及其来源状态履历")
class RuntimeProjection {
    private final JdbcTemplate db;
    private final RuntimeDailyStore daily;
    private final ObjectMapper json;
    private final Ids ids;

    RuntimeProjection(JdbcTemplate db, RuntimeDailyStore daily, ObjectMapper json, Ids ids) {
        this.db = db;
        this.daily = daily;
        this.json = json;
        this.ids = ids;
    }

    static boolean operating(EquipmentRef parent) {
        return "RUNNING".equals(parent.useStatus()) || "STANDBY".equals(parent.useStatus());
    }

    static void requireAllowed(EquipmentRef parent, RunEventType type) {
        if (!operating(parent) || (parent.usageBlocked() && type == RunEventType.START))
            throw new BizException(AssetErrors.RUN_ACTION_INVALID);
    }

    private String target(EquipmentRef parent, RuntimeTimeline old, RuntimeTimeline line) {
        // 没有事实、历史中段纠错、存在缺口、流程占用或禁用，不借重算覆盖当前业务状态。
        if (line.last() == null
                || line.needsReview()
                || !operating(parent)
                || Objects.equals(old.last(), line.last())) return parent.useStatus();
        if (line.last().type() == RunEventType.STOP) return "STANDBY";
        return parent.usageBlocked() ? parent.useStatus() : "RUNNING";
    }

    EquipmentRef update(
            Access locked,
            RuntimeTimeline old,
            RuntimeTimeline line,
            Row cause,
            OffsetDateTime now) {
        var parent = locked.parent();
        var user = locked.actor();
        var status = target(parent, old, line);
        var at = now.toInstant();
        var last = line.last() == null ? null : line.last().at().atOffset(ZoneOffset.UTC);
        if (db.update(
                        """
                update asset.equipment set running=?, cumulative_runtime_hours=?, last_run_event_at=?,
                    use_status=?, updated_by=?, updated_at=?, version=version+1
                where id=? and version=? and use_status=?
                """,
                        line.runningAt(at),
                        line.cumulative(at).hours(),
                        last,
                        status,
                        user.userId(),
                        now,
                        parent.id(),
                        parent.version(),
                        parent.useStatus())
                != 1) throw conflict();

        var earliest = old.affectedSince(cause.at().toInstant());
        daily.rebuild(parent.id(), line, now, earliest.atZone(RuntimeTimeline.ZONE).toLocalDate());
        if (!parent.useStatus().equals(status)) {
            var reason = cause.voided() ? cause.reason() : "按设备启停登记更新使用状态";
            var attrs =
                    Map.of("oldStatus", parent.useStatus(), "newStatus", status, "reason", reason);
            // 这是当前受理时刻发生的状态变化，不把今天的位置回填到历史启停上。
            if (db.update(
                            """
                    insert into asset.equipment_event(id, created_at, created_by, equipment_id,
                        location_id, event_type, occurred_at, title, description, attrs, source_doc_type,
                        source_doc_id, operator_id, operator_name)
                    values(?,?,?,?,?,'USE_STATUS',?,?,?,cast(? as jsonb),'RUN_EVENT',?,?,?)
                    """,
                            ids.newId(),
                            now,
                            user.userId(),
                            parent.id(),
                            parent.locationId(),
                            now,
                            "启停登记变更使用状态",
                            reason,
                            json.writeValueAsString(attrs),
                            cause.id(),
                            user.userId(),
                            user.getUsername())
                    != 1) throw conflict();
        }
        return parent.withStatuses(status, parent.techStatus(), Math.addExact(parent.version(), 1));
    }
}
