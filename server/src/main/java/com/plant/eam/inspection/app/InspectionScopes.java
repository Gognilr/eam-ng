package com.plant.eam.inspection.app;

import com.plant.eam.common.security.*;
import java.util.*;
import org.springframework.context.annotation.*;
import org.springframework.jdbc.core.JdbcTemplate;

@Configuration(proxyBeanMethods = false)
@NoDataScope(reason = "仅向平台归属 SPI 提供属地，业务详情另逐一复核关联对象")
class InspectionScopes {
    private record Ownership(String docType, JdbcTemplate db) implements DocScopeApi {
        public Optional<DocumentScope> scopeOf(UUID id) {
            var owners =
                    switch (docType) {
                        case "SPECIAL_CHECK" ->
                                db.queryForList(
                                        "select org_id from inspection.special_subtask where id=?",
                                        UUID.class,
                                        id);
                        case "INSP_CARE" ->
                                db.queryForList(
                                        "select owner_org_id from inspection.care_unit where id=?",
                                        UUID.class,
                                        id);
                        case "INSP_CHECKPOINT" ->
                                db.queryForList(
                                        "select owner_org_id from inspection.checkpoint where id=?",
                                        UUID.class,
                                        id);
                        case "INSP_ROUTE" ->
                                db.queryForList(
                                        "select owner_org_id from inspection.route where id=?",
                                        UUID.class,
                                        id);
                        case "INSP_OBJ_GROUP" ->
                                db.queryForList(
                                        "select owner_org_id from inspection.obj_group where id=?",
                                        UUID.class,
                                        id);
                        case "INSP_PLAN" ->
                                db.queryForList(
                                        """
                                        select owner_org_id from inspection.plan where id=? and (not risk_check or risk_measure_id is not null)""",
                                        UUID.class,
                                        id);
                        case "INSP_TASK" ->
                                db.queryForList(
                                        """
                                        select owner_org_id from inspection.task where id=? and (not risk_check or risk_measure_id is not null)""",
                                        UUID.class,
                                        id);
                        default -> List.<UUID>of();
                    };
            return owners.stream()
                    .map(owner -> new DocumentScope(Set.of(owner), null, null, true, false, false))
                    .findFirst();
        }
    }

    @Bean
    DocScopeApi specialTaskScope(JdbcTemplate db) {
        return new Ownership("SPECIAL_CHECK", db);
    }

    @Bean
    DocScopeApi careUnitScope(JdbcTemplate db) {
        return new Ownership("INSP_CARE", db);
    }

    @Bean
    DocScopeApi inspectionPlanScope(JdbcTemplate db) {
        return new Ownership("INSP_PLAN", db);
    }

    // B03 §4.1 任务只提供对象范围，不作为审批单据登记。
    @Bean
    DocScopeApi inspectionTaskScope(JdbcTemplate db) {
        return new Ownership("INSP_TASK", db);
    }

    @Bean
    DocScopeApi inspectionCheckpointScope(JdbcTemplate db) {
        return new Ownership("INSP_CHECKPOINT", db);
    }

    @Bean
    DocScopeApi inspectionRouteScope(JdbcTemplate db) {
        return new Ownership("INSP_ROUTE", db);
    }

    @Bean
    DocScopeApi inspectionObjectGroupScope(JdbcTemplate db) {
        return new Ownership("INSP_OBJ_GROUP", db);
    }
}
