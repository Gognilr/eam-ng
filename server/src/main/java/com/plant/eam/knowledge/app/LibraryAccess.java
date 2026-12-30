package com.plant.eam.knowledge.app;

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
import com.plant.eam.knowledge.api.ReadCampaignApi.Audience;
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
import tools.jackson.databind.ObjectMapper;

@Service
@Transactional
@NoDataScope(reason = "发布范围、原编制人、在职身份及关联设备逐项重查，文件不能借旧投递放行")
public class LibraryAccess implements com.plant.eam.file.spi.PrivateFileOwnerProvider {
    private final JdbcTemplate db;
    private final CurrentUserApi current;
    private final UserQueryApi users;
    private final OrgQueryApi org;
    private final RoleMembershipApi roles;
    private final PermissionApi rights;
    private final DataScopeChecker access;
    private final Clock clock;
    private final AuditApi audit;
    private final NotifyApi notify;
    private final ObjectMapper json;
    private final UserScopeApi delivery;

    public LibraryAccess(
            JdbcTemplate db,
            CurrentUserApi current,
            UserQueryApi users,
            OrgQueryApi org,
            RoleMembershipApi roles,
            PermissionApi rights,
            DataScopeChecker access,
            Clock clock,
            AuditApi audit,
            NotifyApi notify,
            ObjectMapper json,
            UserScopeApi delivery) {
        this.delivery = delivery;
        this.db = db;
        this.current = current;
        this.users = users;
        this.org = org;
        this.roles = roles;
        this.rights = rights;
        this.access = access;
        this.clock = clock;
        this.audit = audit;
        this.notify = notify;
        this.json = json;
    }

    static BizException absent() {
        return new BizException(CommonErrors.NOT_FOUND);
    }

    static BizException bad() {
        return new BizException(CommonErrors.BAD_REQUEST);
    }

    static BizException conflict() {
        return new BizException(CommonErrors.VERSION_CONFLICT);
    }

    static void check(boolean ok) {
        if (!ok) throw bad();
    }

    LocalDate today() {
        return LocalDate.now(clock.withZone(ZoneId.of("Asia/Shanghai")));
    }

    OffsetDateTime now() {
        return OffsetDateTime.now(clock);
    }

    @org.springframework.beans.factory.annotation.Autowired
    private ObjectProvider<MobileIdentityApi> mobile;

    UUID actor() {
        var u = current.current();
        if ((u.deviceId() != null && !mobile.getObject().currentUserWithinTerminalScope())
                || u.mustChangePassword()
                || u.personId() == null
                || users.user(u.id())
                        .filter(UserRef::active)
                        .filter(r -> u.personId().equals(r.personId()))
                        .isEmpty()
                || !"ACTIVE".equals(org.person(u.personId()).status()))
            throw new BizException(CommonErrors.ACCESS_DENIED);
        return u.id();
    }

    UUID owner() {
        return Optional.ofNullable(
                        users.user(actor()).orElseThrow(LibraryAccess::absent).orgUnitId())
                .orElseThrow(LibraryAccess::absent);
    }

    boolean has(String code) {
        return rights.has(actor(), "knowledge:" + code);
    }

    UUID require(String code) {
        if (!has(code)) throw new BizException(CommonErrors.ACCESS_DENIED);
        return actor();
    }

    void log(String action, UUID id) {
        audit.log(
                new AuditCommand(
                        "BUSINESS",
                        "knowledge." + action,
                        "knowledge",
                        null,
                        id,
                        actor(),
                        null,
                        "受控资料与培训操作",
                        Map.of()));
    }

    void message(UUID user, String topic, String title, UUID id) {
        notify.publish(
                new NotifyCommand(
                        user,
                        "knowledge." + topic,
                        "TODO",
                        title,
                        "请登录资料与学习查看当前可办事项。",
                        null,
                        null));
    }

    void validate(Audience a) {
        check(a != null);
        boolean restricted =
                a.orgId() != null
                        || a.postId() != null
                        || a.roleId() != null
                        || a.specialty() != null;
        check(a.everyone() != restricted);
        if (a.postId() != null && !org.activePost(a.postId())) throw absent();
        if (a.orgId() != null && !"ACTIVE".equals(org.unit(a.orgId()).status())) throw absent();
        if (a.specialty() != null) check(!a.specialty().isBlank());
    }

    boolean allows(UUID id, Audience a) {
        var u = users.user(id).filter(UserRef::active).orElse(null);
        if (u == null || u.personId() == null || a == null) return false;
        var person = org.person(u.personId());
        if (!"ACTIVE".equals(person.status())) return false;
        if (u.restrictedOrgId() != null
                && !u.restrictedOrgId().equals(person.orgUnitId())
                && !org.currentPostOrgUnitIds(person.id()).contains(u.restrictedOrgId()))
            return false;
        return a.everyone()
                || (a.orgId() != null
                        && (a.orgId().equals(person.orgUnitId())
                                || org.currentPostOrgUnitIds(person.id()).contains(a.orgId()))
                        && (u.restrictedOrgId() == null || u.restrictedOrgId().equals(a.orgId())))
                || (a.postId() != null
                        && org.currentPostIds(person.id()).contains(a.postId())
                        && org.activePost(a.postId()))
                || (a.specialty() != null
                        && org.specialtyCodes(person.id()).contains(a.specialty()))
                || role(id, a.roleId());
    }

    boolean role(UUID id, UUID role) {
        return role != null && roles.holds(id, role);
    }

    boolean person(UUID id) {
        return rights.has(actor(), "sys:person:view") && access.canRead("ORG_PERSON", id);
    }

    boolean equipment(UUID id) {
        return id == null
                || rights.has(actor(), "asset:equipment:view") && access.canRead("EQUIPMENT", id);
    }

    Audience audience(String value) {
        return json.readValue(value, Audience.class);
    }

    boolean readable(UUID user, UUID id, boolean history) {
        return db
                .query(
                        """
            select audience,status,effective,equipment_id from knowledge.document_version where id=?
            """,
                        (r, n) -> {
                            String status = r.getString("status");
                            boolean active =
                                    Set.of("PUBLISHED", "ABOLISH_PENDING").contains(status)
                                            || history
                                                    && Set.of("SUPERSEDED", "ABOLISHED")
                                                            .contains(status);
                            UUID equipment = r.getObject("equipment_id", UUID.class);
                            return active
                                    && !r.getObject("effective", LocalDate.class).isAfter(today())
                                    && allows(user, audience(r.getString("audience")))
                                    && (equipment == null
                                            || rights.has(user, "asset:equipment:view")
                                                    && delivery.canReadForDelivery(
                                                            user, "EQUIPMENT", equipment));
                        },
                        id)
                .stream()
                .anyMatch(Boolean.TRUE::equals);
    }

    @org.springframework.beans.factory.annotation.Autowired
    private ObjectProvider<ApprovalQueryApi> approvals;

    boolean reviewing(UUID user, UUID id) {
        if (!user.equals(actor())) return false;
        var bindings =
                db.query(
                        """
            select a.instance_id,v.equipment_id from knowledge.review a join knowledge.document_version v on v.id=a.document_id
            where v.id=? and v.status in ('PENDING_APPROVAL','ABOLISH_PENDING') and a.submitted_version=v.version and a.result is null
            """,
                        (r, n) ->
                                equipment(r.getObject(2, UUID.class))
                                        ? r.getObject(1, UUID.class)
                                        : null,
                        id);
        return !bindings.isEmpty()
                && approvals.getObject().todo(user).stream()
                        .anyMatch(
                                t ->
                                        "KB_DOC".equals(t.docType())
                                                && id.equals(t.docId())
                                                && bindings.contains(t.instanceId()));
    }

    boolean drafts(UUID user, UUID id) {
        return rights.has(user, "knowledge:doc:edit")
                && db
                        .query(
                                """
            select equipment_id from knowledge.document_version where id=? and created_by=?
            and status in ('DRAFT','PENDING_APPROVAL','SCHEDULED') and owner_org_id=?
            """,
                                (r, n) -> equipment(r.getObject(1, UUID.class)),
                                id,
                                user,
                                owner())
                        .stream()
                        .anyMatch(Boolean.TRUE::equals);
    }

    public String docType() {
        return "KB_DOC";
    }

    public boolean canAccess(UUID user, UUID id) {
        return user.equals(actor())
                && (readable(user, id, true) || drafts(user, id) || reviewing(user, id));
    }
}
