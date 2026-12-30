package com.plant.eam.maint.app;

import com.plant.eam.authz.api.DataScopeChecker;
import com.plant.eam.authz.api.PermissionApi;
import com.plant.eam.common.security.UserPrincipal;
import com.plant.eam.maint.spi.WorkEvidence.*;
import com.plant.eam.maint.spi.WorkFactSource;
import com.plant.eam.org.api.OrgQueryApi;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.*;

/** Q-650 只证明内部接单归属和本轮反馈对象，不出具许可或验收结论。 */
@Component
class WorkOrderFacts implements WorkFactSource {
    private final JdbcTemplate db;
    private final OrgQueryApi org;
    private final PermissionApi permissions;
    private final DataScopeChecker access;

    WorkOrderFacts(
            JdbcTemplate db, OrgQueryApi org, PermissionApi permissions, DataScopeChecker access) {
        this.db = db;
        this.org = org;
        this.permissions = permissions;
        this.access = access;
    }

    @Override
    public Set<Kind> supports() {
        return Set.of(Kind.EXECUTOR, Kind.FEEDBACK);
    }

    private record Original(UUID id, Instant at, UUID orgId, UUID location) {}

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<Fact> read(Kind kind, Check check) {
        if (!supports().contains(kind)) return Optional.empty();
        boolean start = kind == Kind.EXECUTOR;
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null
                || !auth.isAuthenticated()
                || !(auth.getPrincipal() instanceof UserPrincipal u)
                || u.personId() == null
                || !u.userId().equals(check.actor())
                || !(start ? "start" : "feedback").equals(check.action())
                || !permissions.has(u.userId(), start ? "maint:wo:execute" : "maint:wo:territory")
                || !permissions.has(u.userId(), "maint:wo:view")
                || !access.canRead("EQUIPMENT", check.equipment())) return Optional.empty();
        access.requireWrite("WO", check.order());
        if (check.command() != null
                && (check.command().path("version").asInt(-1) != check.version()
                        || (!start && check.command().path("reason").asText("").isBlank())))
            return Optional.empty();
        return (start ? assignment(check) : completion(check))
                .stream()
                        .filter(
                                row ->
                                        access.canRead("ASSET_LOCATION", row.location())
                                                && org.currentPostOrgUnitIds(u.personId())
                                                        .contains(row.orgId())
                                                && "ACTIVE".equals(org.unit(row.orgId()).status()))
                        .map(
                                row ->
                                        new Fact(
                                                kind,
                                                check,
                                                new Reference(row.id(), row.at(), Instant.MAX),
                                                new Confirmed()))
                        .findFirst();
    }

    private static Original original(java.sql.ResultSet row, int index)
            throws java.sql.SQLException {
        return new Original(
                row.getObject(1, UUID.class),
                row.getObject(2, OffsetDateTime.class).toInstant(),
                row.getObject(3, UUID.class),
                row.getObject(4, UUID.class));
    }

    private List<Original> assignment(Check check) {
        return db.query(
                """
            select a.id,a.acted_at,w.exec_org_id,w.location_id from maint.work_order w
            join maint.wo_action a on a.wo_id=w.id and a.version<=? and a.actor=w.executor_id
            join maint.exec_unit u on u.org_id=w.exec_org_id and u.specialty_code=w.specialty_code and u.enabled
            where w.id=? and w.equipment_id=? and w.executor_id=?
            and w.pinned->>'MAINT_ACCEPT'=? and a.action='take'
            and a.to_state='PREPARING' and a.acted_at=w.taken_at
            and not exists(select 1 from maint.wo_action d where d.wo_id=w.id and d.version>a.version
                and d.version<=? and (d.action not in ('arrive','prepare-parts','issue','handover','return-stock')
                    or d.actor<>a.actor or d.from_state<>a.to_state or d.to_state<>a.to_state))
            and ((w.version=? and w.status=a.to_state)
              or (w.version=?+1 and w.status='IN_PROGRESS' and exists(
                select 1 from maint.wo_execution x join maint.wo_action s
                on s.wo_id=x.wo_id and s.version=x.version and s.actor=x.actor and s.action=x.action
                where x.wo_id=w.id and x.version=w.version and x.actor=a.actor and x.action='start'
                and s.from_state=a.to_state and s.to_state=w.status and x.command=?::jsonb
                and x.proof->'sources'->'EXECUTOR'->>'id'=a.id::text)))
            for share of w,u
            """,
                WorkOrderFacts::original,
                check.version(),
                check.order(),
                check.equipment(),
                check.actor(),
                check.acceptanceRule().toString(),
                check.version(),
                check.version(),
                check.version(),
                check.command() == null ? null : check.command().toString());
    }

    private List<Original> completion(Check check) {
        return db.query(
                """
            select x.id,x.acted_at,w.owner_org_id,w.location_id from maint.work_order w
            join maint.wo_execution x on x.wo_id=w.id and x.version=w.version and x.actor=w.executor_id
            join maint.wo_action a on a.wo_id=w.id and a.version=x.version and a.actor=x.actor and a.action=x.action
            where w.id=? and w.version=? and w.equipment_id=? and w.executor_id<>?
            and w.pinned->>'MAINT_ACCEPT'=? and w.status='PENDING_ACCEPTANCE' and x.action='complete'
            and x.proof is not null and a.to_state=w.status
            and not exists(select 1 from maint.wo_execution f where f.completion_id=x.id and f.action='feedback')
            for share of w
            """,
                WorkOrderFacts::original,
                check.order(),
                check.version(),
                check.equipment(),
                check.actor(),
                check.acceptanceRule().toString());
    }
}
