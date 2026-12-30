package com.plant.eam.maint.app;

import com.plant.eam.approval.api.*;
import com.plant.eam.asset.api.*;
import com.plant.eam.audit.api.*;
import com.plant.eam.authz.api.*;
import com.plant.eam.common.*;
import com.plant.eam.common.security.*;
import com.plant.eam.config.api.*;
import com.plant.eam.iam.api.*;
import com.plant.eam.maint.api.*;
import com.plant.eam.maint.spi.WorkEvidence.Reference;
import com.plant.eam.notify.api.*;
import com.plant.eam.org.api.*;
import com.plant.eam.rule.api.*;
import com.plant.eam.schedule.api.*;
import jakarta.validation.constraints.*;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

@Service
@Transactional
@NoDataScope(reason = "按当前任职、动作权限、所属范围与实物逐条核验，后台仅处理已绑定来源")
public class MaintenanceQuality implements com.plant.eam.maint.spi.QualityPlanSource {
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final DataScopeChecker scope;

    public MaintenanceQuality(JdbcTemplate db, ObjectMapper json, DataScopeChecker scope) {
        this.db = db;
        this.json = json;
        this.scope = scope;
    }

    public Optional<Plan> current(UUID order, UUID equipment, UUID round) {
        if (!scope.canRead("WO", order) || !scope.canRead("EQUIPMENT", equipment))
            return Optional.empty();
        return db
                .query(
                        """
            select m.original,m.source_key,m.created_at from maint.wo_maintenance m
            join maint.work_order w on w.id=m.wo_id where w.id=? and w.equipment_id=?
            """,
                        (q, n) -> {
                            var original =
                                    json.readValue(q.getString(1), MaintenanceOrderApi.Order.class);
                            var points =
                                    original.tasks().stream()
                                            .flatMap(t -> t.steps().stream())
                                            .filter(x -> x.control() != null)
                                            .map(
                                                    x ->
                                                            new Point(
                                                                    x.id(),
                                                                    x.control(),
                                                                    x.text()
                                                                            + " · "
                                                                            + Objects.toString(
                                                                                    x.standard(),
                                                                                    ""),
                                                                    x.measured()))
                                            .toList();
                            return new Plan(
                                    order,
                                    equipment,
                                    round,
                                    new Reference(
                                            q.getObject(2, UUID.class),
                                            q.getObject(3, OffsetDateTime.class).toInstant(),
                                            Instant.MAX),
                                    points);
                        },
                        order,
                        equipment)
                .stream()
                .filter(plan -> !plan.points().isEmpty())
                .findFirst();
    }

    public Optional<Decision> verified(Plan plan, Point point) {
        return Optional.empty();
    }
}
