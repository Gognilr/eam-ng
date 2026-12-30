package com.plant.eam.contractor.app;

import com.plant.eam.approval.api.*;
import com.plant.eam.audit.api.*;
import com.plant.eam.authz.api.*;
import com.plant.eam.common.*;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.*;
import com.plant.eam.config.api.*;
import com.plant.eam.file.api.*;
import com.plant.eam.iam.api.*;
import com.plant.eam.knowledge.api.*;
import com.plant.eam.notify.api.*;
import com.plant.eam.org.api.*;
import com.plant.eam.rule.api.*;
import jakarta.validation.constraints.*;
import java.time.*;
import java.util.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional
@NoDataScope(reason = "原账号与单位属地专业整条授权，附件沿用所属单位和人员查看权，写操作锁后重核")
public class ContractorAccess implements com.plant.eam.file.spi.PrivateFileOwnerProvider {
    private final CurrentUserApi current;
    private final UserQueryApi users;
    private final PermissionApi rights;
    private final UserScopeApi scopes;
    private final JdbcTemplate db;
    private final AuditApi audit;
    private final Clock clock;
    private final TerminalCapabilityApi terminal;
    private final OrgQueryApi org;

    public ContractorAccess(
            CurrentUserApi current,
            UserQueryApi users,
            PermissionApi rights,
            UserScopeApi scopes,
            JdbcTemplate db,
            AuditApi audit,
            Clock clock,
            TerminalCapabilityApi terminal,
            OrgQueryApi org) {
        this.current = current;
        this.users = users;
        this.rights = rights;
        this.scopes = scopes;
        this.db = db;
        this.audit = audit;
        this.clock = clock;
        this.terminal = terminal;
        this.org = org;
    }

    static BizException absent() {
        return new BizException(CommonErrors.NOT_FOUND);
    }

    static BizException conflict() {
        return new BizException(CommonErrors.VERSION_CONFLICT);
    }

    static void valid(boolean ok) {
        if (!ok) throw new BizException(CommonErrors.BAD_REQUEST);
    }

    LocalDate day() {
        return LocalDate.now(clock.withZone(ZoneId.of("Asia/Shanghai")));
    }

    OffsetDateTime now() {
        return OffsetDateTime.now(clock);
    }

    @org.springframework.beans.factory.annotation.Autowired
    private ObjectProvider<MobileIdentityApi> mobile;

    UUID actor() {
        var user = current.current();
        if ((user.deviceId() != null && !mobile.getObject().currentUserWithinTerminalScope())
                || user.mustChangePassword()
                || user.personId() == null
                || users.user(user.id())
                        .filter(UserRef::active)
                        .filter(u -> user.personId().equals(u.personId()))
                        .isEmpty()
                || !"ACTIVE".equals(org.person(user.personId()).status()))
            throw new BizException(CommonErrors.ACCESS_DENIED);
        return user.id();
    }

    UUID device() {
        actor();
        var device = current.current().deviceId();
        if (device == null || !terminal.lockForPull())
            throw new BizException(CommonErrors.ACCESS_DENIED);
        return device;
    }

    boolean has(String code) {
        return rights.has(actor(), "contractor:" + code);
    }

    UUID require(String code) {
        if (!has(code)) throw new BizException(CommonErrors.ACCESS_DENIED);
        return actor();
    }

    void log(String action, UUID target) {
        audit.log(
                new AuditCommand(
                        "BUSINESS",
                        "contractor." + action,
                        "contractor",
                        null,
                        target,
                        actor(),
                        null,
                        "承包商档案与准入办理",
                        Map.of()));
    }

    boolean permits(UUID owner, String specialty, boolean write) {
        var scope = scopes.scopeOf(actor(), "CONTRACTOR_COMPANY", write);
        return scope.includesDocument(
                null, new DocumentScope(Set.of(owner), specialty, null, true, true, false), write);
    }

    boolean allowed(UUID id, boolean write) {
        return db
                .query(
                        "select owner_org_id,specialty_code from contractor.company where id=?",
                        (r, n) -> permits(r.getObject(1, UUID.class), r.getString(2), write),
                        id)
                .stream()
                .anyMatch(Boolean.TRUE::equals);
    }

    void company(UUID id, boolean write) {
        require("company:view");
        if (!allowed(id, write)) throw absent();
        if (write) {
            db.queryForObject(
                    "select id from contractor.company where id=? for update", UUID.class, id);
            if (!allowed(id, true) || !allowed(id, false)) throw absent();
        }
    }

    UUID person(UUID id, boolean write) {
        require("person:view");
        UUID company =
                db
                        .queryForList(
                                "select company_id from contractor.ext_person where id=?",
                                UUID.class,
                                id)
                        .stream()
                        .findFirst()
                        .orElseThrow(ContractorAccess::absent);
        company(company, write);
        if (write) lock(company, id);
        return company;
    }

    void lock(UUID company, UUID person) {
        if (db.queryForList(
                        "select id from contractor.ext_person where company_id=? and id=? for update",
                        UUID.class,
                        company,
                        person)
                .isEmpty()) throw absent();
    }

    public String docType() {
        return "CTR_CREDENTIAL";
    }

    public boolean canAccess(UUID user, UUID id) {
        if (!user.equals(actor()) || !has("company:view")) return false;
        return db
                .query(
                        "select company_id,person_id from contractor.credential where id=?",
                        (r, n) ->
                                allowed(r.getObject(1, UUID.class), false)
                                        && (r.getObject(2) == null || has("person:view")),
                        id)
                .stream()
                .anyMatch(Boolean.TRUE::equals);
    }
}
