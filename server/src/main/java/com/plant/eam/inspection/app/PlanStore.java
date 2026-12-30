package com.plant.eam.inspection.app;

import static com.plant.eam.inspection.api.PlanModel.*;
import static com.plant.eam.inspection.app.InspectionAccess.*;

import com.plant.eam.common.security.*;
import java.sql.*;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.*;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

@Component
@NoDataScope(reason = "仅供计划服务按对象读写校验，列表先限属地再核全部引用；后台只锁已启用的日常计划")
class PlanStore {
    private final JdbcTemplate db;
    private final NamedParameterJdbcTemplate write;
    private final ObjectMapper json;

    PlanStore(JdbcTemplate db, ObjectMapper json) {
        this.db = db;
        this.json = json;
        this.write = new NamedParameterJdbcTemplate(db);
    }

    record Plan(
            UUID id,
            int version,
            PlanDefinition definition,
            TaskTarget target,
            String reason,
            String unitReason,
            OffsetDateTime keepThrough) {
        boolean active() {
            return definition.enabled() && reason == null && unitReason == null;
        }
    }

    private Plan row(ResultSet r, int n) throws SQLException {
        return new Plan(
                r.getObject("id", UUID.class),
                r.getInt("version"),
                json.readValue(r.getString("definition"), PlanDefinition.class),
                json.readValue(r.getString("target_snapshot"), TaskTarget.class),
                r.getString("pause_reason"),
                r.getString("unit_pause_reason"),
                r.getObject("keep_through", OffsetDateTime.class));
    }

    Plan find(UUID id, boolean lock) {
        String query =
                lock
                        ? "select * from inspection.plan where id=? and (not risk_check or risk_measure_id is not null) for update"
                        : "select * from inspection.plan where id=? and (not risk_check or risk_measure_id is not null)";
        return db.query(query, this::row, id).stream()
                .findFirst()
                .orElseThrow(InspectionAccess::missing);
    }

    void verifyRiskMaterial(UUID id, TaskSnapshot snapshot) {
        db.query(
                """
            select risk_equipment,risk_item,risk_content from inspection.plan where id=? and risk_check
            """,
                q -> {
                    TaskMaterial.requireRisk(
                            snapshot,
                            q.getObject(1, UUID.class),
                            q.getObject(2, UUID.class),
                            q.getString(3));
                },
                id);
    }

    boolean risk(UUID id) {
        return Boolean.TRUE.equals(
                db.queryForObject(
                        "select risk_check from inspection.plan where id=?", Boolean.class, id));
    }

    boolean stopped(UUID id) {
        return Boolean.TRUE.equals(
                db.queryForObject(
                        "select risk_paused from inspection.plan where id=?", Boolean.class, id));
    }

    static String organizations(ScopeFilter scope) {
        return "{" + String.join(",", scope.orgIds().stream().map(UUID::toString).toList()) + "}";
    }

    List<Plan> search(
            ScopeFilter scope,
            String q,
            UUID unit,
            UUID team,
            UUID post,
            Boolean enabled,
            Boolean paused) {
        return db.query(
                """
                select * from inspection.plan where (not risk_check or risk_measure_id is not null) and (? or owner_org_id=any(cast(? as uuid[])))
                and position(lower(?) in lower(code || ' ' || name))>0
                and (cast(? as uuid) is null or unit_id=?) and (cast(? as uuid) is null or exec_org_id=?)
                and (cast(? as uuid) is null or exec_post_id=?)
                and (cast(? as boolean) is null or enabled=?) and (cast(? as boolean) is null or (paused or unit_paused)=?)
                order by code,id
                """,
                this::row,
                scope.allOrganizations(),
                organizations(scope),
                Objects.toString(q, ""),
                unit,
                unit,
                team,
                team,
                post,
                post,
                enabled,
                enabled,
                paused,
                paused);
    }

    List<UUID> enabled(LocalDate today, LocalDate until) {
        return db.queryForList(
                """
                select id from inspection.plan where enabled and not paused and not unit_paused and not risk_paused and (not risk_check or risk_measure_id is not null)
                and valid_from<=? and (valid_to is null or valid_to>=?) order by id
                """,
                UUID.class,
                until,
                today);
    }

    // 仅在本事务内使用。与计划编辑、装置批停共用锁，避免新建计划穿过集合校验。
    void serializeChanges() {
        db.queryForList(
                "select pg_advisory_xact_lock(hashtextextended('inspection.plan.changes',0))");
    }

    boolean unitPaused(UUID unit) {
        return Boolean.TRUE.equals(
                db.queryForObject(
                        """
                        select exists(select 1 from inspection.plan where unit_id=? and unit_paused and (not risk_check or risk_measure_id is not null))
                        """,
                        Boolean.class,
                        unit));
    }

    List<UUID> byUnit(UUID unit) {
        return db.queryForList(
                """
                select id from inspection.plan where unit_id=? and (not risk_check or risk_measure_id is not null) order by id for update
                """,
                UUID.class,
                unit);
    }

    void save(Plan plan, UUID user, OffsetDateTime at) {
        var d = plan.definition();
        var p =
                new MapSqlParameterSource("id", plan.id())
                        .addValue("actor", user)
                        .addValue("at", at)
                        .addValue("old", plan.version() - 1)
                        .addValue("name", d.name())
                        .addValue("code", d.code())
                        .addValue("kind", d.targetKind().name())
                        .addValue("targetVersion", d.targetVersion())
                        .addValue("route", d.targetKind() == PlanTarget.ROUTE ? d.targetId() : null)
                        .addValue(
                                "groupId",
                                d.targetKind() == PlanTarget.OBJ_GROUP ? d.targetId() : null)
                        .addValue(
                                "position",
                                d.targetKind() == PlanTarget.SWITCH ? d.targetId() : null)
                        .addValue("layer", d.layer().name())
                        .addValue("freq", d.frequency().kind().name())
                        .addValue("params", json.writeValueAsString(d.frequency()))
                        .addValue("minutes", d.windowMinutes())
                        .addValue("owner", d.ownerOrgId())
                        .addValue("unit", d.unitId())
                        .addValue("team", d.execOrgId())
                        .addValue("post", d.execPostId())
                        .addValue("postOrg", d.execPostOrgId())
                        .addValue("nfc", d.nfcRequired())
                        .addValue("start", d.validFrom())
                        .addValue("end", d.validTo())
                        .addValue("enabled", d.enabled())
                        .addValue("paused", plan.reason() != null)
                        .addValue("reason", plan.reason())
                        .addValue("unitPaused", plan.unitReason() != null)
                        .addValue("unitReason", plan.unitReason())
                        .addValue("keep", plan.keepThrough())
                        .addValue("definition", json.writeValueAsString(d))
                        .addValue("target", json.writeValueAsString(plan.target()));
        if (plan.version() == 0)
            InspectionDirectory.save(
                    () ->
                            write.update(
                                    """
                                    insert into inspection.plan(id,created_at,created_by,code,name,target_kind,target_version,
                                      route_id,obj_group_id,position_group_id,layer,freq_kind,freq_params,window_minutes,
                                      owner_org_id,unit_id,exec_org_id,exec_post_id,exec_post_org_id,nfc_required,valid_from,valid_to,
                                      enabled,definition,target_snapshot)
                                    values(:id,:at,:actor,:code,:name,:kind,:targetVersion,:route,:groupId,:position,:layer,:freq,
                                      cast(:params as jsonb),:minutes,:owner,:unit,:team,:post,:postOrg,:nfc,:start,:end,:enabled,
                                      cast(:definition as jsonb),cast(:target as jsonb))
                                    """,
                                    p));
        else
            InspectionDirectory.save(
                    () ->
                            write.update(
                                    """
                                    update inspection.plan set version=version+1,updated_by=:actor,updated_at=:at,code=:code,name=:name,
                                      target_kind=:kind,target_version=:targetVersion,route_id=:route,obj_group_id=:groupId,
                                      position_group_id=:position,layer=:layer,freq_kind=:freq,freq_params=cast(:params as jsonb),
                                      window_minutes=:minutes,owner_org_id=:owner,unit_id=:unit,exec_org_id=:team,
                                      exec_post_id=:post,exec_post_org_id=:postOrg,nfc_required=:nfc,valid_from=:start,valid_to=:end,
                                      enabled=:enabled,paused=:paused,pause_reason=:reason,unit_paused=:unitPaused,
                                      unit_pause_reason=:unitReason,keep_through=:keep,
                                      definition=cast(:definition as jsonb),target_snapshot=cast(:target as jsonb)
                                    where id=:id and version=:old and (not risk_check or risk_measure_id is not null)
                                    """,
                                    p));
    }
}
