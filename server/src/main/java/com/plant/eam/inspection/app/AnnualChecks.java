package com.plant.eam.inspection.app;

import com.plant.eam.common.security.NoDataScope;
import com.plant.eam.inspection.api.AnnualCheckApi;
import com.plant.eam.inspection.api.FieldModel.SpecialIssue;
import java.time.OffsetDateTime;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

@Service
@Transactional(propagation = Propagation.MANDATORY)
@NoDataScope(reason = "专项下发沿已有权限；回读须原专项任务实物、执行记录和范围同时一致")
class AnnualChecks implements AnnualCheckApi {
    private final FieldDesk desk;
    private final JdbcTemplate db;
    private final InspectionAccess access;

    AnnualChecks(FieldDesk desk, JdbcTemplate db, InspectionAccess access) {
        this.desk = desk;
        this.db = db;
        this.access = access;
    }

    public UUID issueFor(
            UUID task,
            UUID equipment,
            UUID template,
            UUID classification,
            UUID org,
            OffsetDateTime due,
            UUID op) {
        var locked = access.locks.lockEquipment(equipment);
        if (!classification.equals(locked.classId())) throw InspectionAccess.missing();
        var id =
                desk.issue(
                                template,
                                new SpecialIssue(
                                        "CLASS", classification, List.of(org), due, null, null),
                                op)
                        .id();
        db.update(
                "insert into inspection.annual_equipment(check_id,equipment_id,task_id) values(?,?,?)",
                id,
                equipment,
                task);
        return id;
    }

    public boolean accepted(UUID check, UUID task, UUID equipment, boolean pass) {
        access.require(FieldDesk.PROGRESS);
        return db
                .query(
                        """
            select s.id from inspection.annual_equipment e join inspection.special_check c on c.id=e.check_id
            join inspection.special_subtask s on s.check_id=c.id
            where c.id=? and e.task_id=? and e.equipment_id=? and c.closed_at is not null
            and exists(select 1 from inspection.special_record r where r.subtask_id=s.id and r.equipment_id=e.equipment_id)
            and not exists(select 1 from inspection.special_record r where r.subtask_id=s.id
               and (r.equipment_id is distinct from e.equipment_id or (? and r.result='ISSUE')))
            """,
                        (r, n) ->
                                access.checker.canRead("SPECIAL_CHECK", r.getObject(1, UUID.class)),
                        check,
                        task,
                        equipment,
                        pass)
                .stream()
                .anyMatch(Boolean::booleanValue);
    }
}
