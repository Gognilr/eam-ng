package com.plant.eam.maint.app;

import com.plant.eam.asset.api.EquipmentOccurrenceApi;
import com.plant.eam.common.security.NoDataScope;
import com.plant.eam.maint.api.*;
import java.time.OffsetDateTime;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

@Service
@NoDataScope(reason = "工单原入口核对安装、创建权和对象范围，回写核对所绑定的整改来源和持久化动作")
@Transactional(propagation = Propagation.MANDATORY)
class Rectifications implements RectificationApi, ComplianceOrderApi {
    private final WorkOrderService work;
    private final EquipmentOccurrenceApi locations;
    private final JdbcTemplate db;

    Rectifications(WorkOrderService work, EquipmentOccurrenceApi locations, JdbcTemplate db) {
        this.work = work;
        this.locations = locations;
        this.db = db;
    }

    public WorkOrderApi.Result draft(
            UUID source,
            int version,
            UUID equipment,
            UUID location,
            OffsetDateTime found,
            String issue,
            String type) {
        if (!Set.of("FAULT", "SMALL_WORKS").contains(type)) throw WorkOrderService.bad();
        var match = locations.require(equipment, location, found);
        var row =
                work.create(
                        new WorkOrderService.FaultReport(
                                equipment, location, match.installationId(), found, issue),
                        type,
                        "HAZARD",
                        null);
        db.update(
                "insert into maint.wo_rectification(wo_id,hazard_id,hazard_version,created_by) values(?,?,?,?)",
                row.id(),
                source,
                version,
                work.actor().userId());
        return new WorkOrderApi.Result(row.id(), row.docNo(), row.version(), row.status());
    }

    public UUID correction(
            UUID task,
            int version,
            UUID equipment,
            UUID location,
            OffsetDateTime found,
            String issue,
            String type) {
        if (!Set.of("FAULT", "SMALL_WORKS").contains(type)) throw WorkOrderService.bad();
        var match = locations.require(equipment, location, found);
        var row =
                work.create(
                        new WorkOrderService.FaultReport(
                                equipment, location, match.installationId(), found, issue),
                        type,
                        "COMPLIANCE",
                        null);
        db.update(
                "insert into maint.wo_compliance(wo_id,task_id,source_version) values(?,?,?)",
                row.id(),
                task,
                version);
        return row.id();
    }

    public boolean closed(UUID task, UUID order, UUID equipment) {
        return !db.queryForList(
                        """
                select w.id from maint.work_order w join maint.wo_compliance c on w.id=c.wo_id
                where c.task_id=? and w.id=? and w.equipment_id=? and w.status='CLOSED' and w.source_type='COMPLIANCE'
                for share of w
                """,
                        UUID.class,
                        task,
                        order,
                        equipment)
                .isEmpty();
    }

    public boolean proven(Transition e) {
        return !db.queryForList(
                        """
            select w.id from maint.work_order w join maint.wo_rectification r on w.id=r.wo_id
            join maint.wo_action a on a.wo_id=w.id and a.version=w.version and a.to_state=w.status
            where w.source_type='HAZARD' and w.id=? and r.hazard_id=? and w.version=? and w.status=? and a.acted_at=?
            """,
                        UUID.class,
                        e.order(),
                        e.source(),
                        e.version(),
                        e.state(),
                        e.at())
                .isEmpty();
    }

    public boolean convertedToProject(UUID order, int version) {
        return !db.queryForList(
                        "select wo_id from maint.project_order where wo_id=? and source_version=? and subitem_id is null",
                        UUID.class,
                        order,
                        version - 1)
                .isEmpty();
    }
}
