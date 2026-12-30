package com.plant.eam.contractor.app;

import com.plant.eam.authz.api.*;
import com.plant.eam.common.security.*;
import com.plant.eam.contractor.api.ExecutionDirectory;
import com.plant.eam.org.api.OrgQueryApi;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(readOnly = true)
@NoDataScope(reason = "按工单实时可读范围及本单属地和专业限定名录，接单另核原映射和当前岗位")
class ExecutionDirectoryService implements ExecutionDirectory {
    private final JdbcTemplate db;
    private final PermissionApi rights;
    private final DataScopeChecker access;
    private final UserScopeApi scopes;
    private final OrgQueryApi org;
    private final Clock clock;
    private final QualificationLedger ledger;

    ExecutionDirectoryService(
            JdbcTemplate db,
            PermissionApi rights,
            DataScopeChecker access,
            UserScopeApi scopes,
            OrgQueryApi org,
            Clock clock,
            QualificationLedger ledger) {
        this.ledger = ledger;
        this.db = db;
        this.rights = rights;
        this.access = access;
        this.scopes = scopes;
        this.org = org;
        this.clock = clock;
    }

    private UserPrincipal actor(UUID order) {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null
                || !auth.isAuthenticated()
                || !(auth.getPrincipal() instanceof UserPrincipal u)
                || !rights.has(u.userId(), "maint:wo:view")
                || !access.canRead("WO", order)) return null;
        return u;
    }

    public List<CompanyChoice> choices(UUID order, UUID owner, String specialty) {
        return companies(order, owner, specialty, "maint:wo:dispatch");
    }

    public List<CompanyChoice> repairChoices(UUID order, UUID owner, String specialty) {
        return companies(order, owner, specialty, "maint:wo:execute");
    }

    private List<CompanyChoice> companies(
            UUID order, UUID owner, String specialty, String required) {
        var user = actor(order);
        if (user == null
                || !rights.has(user.userId(), required)
                || !rights.has(user.userId(), "contractor:company:view")
                || !scopes.scopeOf(user.userId(), "WO", true).includes(owner)) return List.of();
        var at = OffsetDateTime.now(clock);
        return db
                .query(
                        """
                select id,name,linked_org_id from contractor.company
                where enabled and owner_org_id=? and specialty_code=? and valid_from<=?
                  and (valid_to is null or valid_to>?) order by name,id
                """,
                        (r, n) ->
                                new CompanyChoice(
                                        r.getObject(1, UUID.class),
                                        r.getString(2),
                                        r.getObject(3, UUID.class)),
                        owner,
                        specialty,
                        at,
                        at)
                .stream()
                .filter(c -> ledger.usable(c.id(), false))
                .filter(
                        c ->
                                c.linkedOrgId() == null
                                        || "ACTIVE".equals(org.unit(c.linkedOrgId()).status()))
                .toList();
    }

    public boolean assigned(
            UUID order, UUID company, UUID owner, String specialty, UUID organization) {
        var user = actor(order);
        if (user == null
                || organization == null
                || user.personId() == null
                || !ledger.usable(company, false)
                || !org.currentPostOrgUnitIds(user.personId()).contains(organization)
                || !"ACTIVE".equals(org.unit(organization).status())) return false;
        var at = OffsetDateTime.now(clock);
        return Boolean.TRUE.equals(
                db.queryForObject(
                        """
                select exists(select 1 from contractor.company where id=? and enabled and owner_org_id=?
                  and specialty_code=? and linked_org_id=? and valid_from<=? and (valid_to is null or valid_to>?))
                """,
                        Boolean.class,
                        company,
                        owner,
                        specialty,
                        organization,
                        at,
                        at));
    }
}
