package com.plant.eam.project.app;

import com.plant.eam.approval.api.*;
import com.plant.eam.asset.api.*;
import com.plant.eam.audit.api.*;
import com.plant.eam.authz.api.*;
import com.plant.eam.common.*;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.*;
import com.plant.eam.config.api.*;
import com.plant.eam.iam.api.*;
import com.plant.eam.lifecycle.api.*;
import com.plant.eam.notify.api.*;
import com.plant.eam.org.api.*;
import com.plant.eam.project.api.ProjectModel.*;
import com.plant.eam.rule.api.*;
import java.time.*;
import java.util.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import tools.jackson.databind.*;

@Service
@Transactional
@NoDataScope(reason = "按当前任职和动作权限逐件核对原件范围，系统回执仅按绑定来源和持久化版本办理")
public class ProjectStore {
    private static final int TEXT_LENGTH = 4000;

    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final Clock clock;
    private final Ids ids;
    private final CurrentUserApi current;
    private final UserQueryApi users;
    private final OrgQueryApi org;
    private final PermissionApi rights;
    private final DataScopeChecker scope;
    private final UserScopeApi scopes;
    private final ObjectProvider<MobileIdentityApi> mobile;
    private final AuditApi audit;
    private final ObjectProvider<ApprovalService> approvals;
    private final RuleEngine rules;
    private final NumberingApi numbers;
    private final NotifyApi notices;

    public ProjectStore(
            JdbcTemplate db,
            ObjectMapper json,
            Clock clock,
            Ids ids,
            CurrentUserApi current,
            UserQueryApi users,
            OrgQueryApi org,
            PermissionApi rights,
            DataScopeChecker scope,
            UserScopeApi scopes,
            ObjectProvider<MobileIdentityApi> mobile,
            AuditApi audit,
            ObjectProvider<ApprovalService> approvals,
            RuleEngine rules,
            NumberingApi numbers,
            NotifyApi notices) {
        this.db = db;
        this.json = json;
        this.clock = clock;
        this.ids = ids;
        this.current = current;
        this.users = users;
        this.org = org;
        this.rights = rights;
        this.scope = scope;
        this.scopes = scopes;
        this.mobile = mobile;
        this.audit = audit;
        this.approvals = approvals;
        this.rules = rules;
        this.numbers = numbers;
        this.notices = notices;
    }

    static final String DOC = "PROJECT";

    static BizException hidden() {
        return new BizException(CommonErrors.NOT_FOUND);
    }

    static BizException denied() {
        return new BizException(CommonErrors.ACCESS_DENIED);
    }

    static BizException conflict() {
        return new BizException(CommonErrors.VERSION_CONFLICT);
    }

    static void check(boolean valid) {
        if (!valid) throw new BizException(CommonErrors.BAD_REQUEST);
    }

    static void expect(boolean valid) {
        if (!valid) throw conflict();
    }

    static String text(String s) {
        check(s != null && !s.isBlank() && s.length() <= TEXT_LENGTH);
        return s.strip();
    }

    public OffsetDateTime now() {
        return OffsetDateTime.now(clock.withZone(ZoneId.of("Asia/Shanghai")));
    }

    public LocalDate today() {
        return now().toLocalDate();
    }

    public CurrentUser actor() {
        var u = current.current();
        var ref = users.user(u.id()).filter(UserRef::active).orElseThrow(ProjectStore::denied);
        if (u.mustChangePassword()
                || u.personId() == null
                || u.orgUnitId() == null
                || !u.personId().equals(ref.personId())
                || !u.orgUnitId().equals(ref.orgUnitId())
                || !"ACTIVE".equals(org.person(u.personId()).status())
                || !org.currentPostOrgUnitIds(u.personId()).contains(u.orgUnitId())
                || ref.restrictedOrgId() != null && !ref.restrictedOrgId().equals(u.orgUnitId())
                || u.deviceId() != null && !mobile.getObject().currentUserWithinTerminalScope())
            throw denied();
        return u;
    }

    public boolean has(String code) {
        return rights.has(actor().id(), "project:" + code);
    }

    public CurrentUser require(String right) {
        var u = actor();
        if (!has(right)) throw denied();
        return u;
    }

    public String encode(Object data) {
        return json.writeValueAsString(data);
    }

    public UUID replay(UUID op, UUID id, String action, Object input) {
        check(op != null);
        var u = actor();
        db.query("select pg_advisory_xact_lock(hashtextextended(?,0))", rs -> {}, DOC + op);
        return db
                .query(
                        "select doc_id,created_by=? and device_id is not distinct from cast(? as uuid) and action=? and request=?::jsonb from project.revision where op_id=?",
                        (r, n) -> {
                            UUID target = r.getObject(1, UUID.class);
                            expect(r.getBoolean(2) && (id == null || id.equals(target)));
                            scope.requireWrite(DOC, target);
                            return target;
                        },
                        u.id(),
                        u.deviceId(),
                        action,
                        encode(input),
                        op)
                .stream()
                .findFirst()
                .orElse(null);
    }

    public ProjectFile raw(UUID id, boolean write) {
        return db
                .query(
                        write
                                ? "select payload from project.project where id=? for update"
                                : "select payload from project.project where id=? for share",
                        (r, n) -> json.readValue(r.getString(1), ProjectFile.class),
                        id)
                .stream()
                .findFirst()
                .orElseThrow(ProjectStore::hidden);
    }

    public ProjectFile get(UUID id, boolean write) {
        require("project:view");
        var f = raw(id, write);
        scope.requireRead(DOC, id);
        if (write) scope.requireWrite(DOC, id);
        if (f.equipment != null) scope.requireRead("EQUIPMENT", f.equipment);
        if (f.location != null) scope.requireRead("ASSET_LOCATION", f.location);
        if (f.sourceId != null) scope.requireRead(f.sourceType, f.sourceId);
        return f;
    }

    public boolean writable(ProjectFile f) {
        return scopes.scopeOf(actor().id(), DOC, true)
                .includesDocument(
                        f.id,
                        new DocumentScope(
                                Set.of(f.owner),
                                f.specialty,
                                f.domain,
                                true,
                                f.specialty != null,
                                f.domain != null),
                        true);
    }

    public List<ProjectFile> list() {
        require("project:view");
        return db
                .query(
                        "select payload from project.project order by updated_at desc,id",
                        (r, n) -> json.readValue(r.getString(1), ProjectFile.class))
                .stream()
                .filter(
                        f ->
                                scope.canRead(DOC, f.id)
                                        && (f.equipment == null
                                                || scope.canRead("EQUIPMENT", f.equipment))
                                        && (f.location == null
                                                || scope.canRead("ASSET_LOCATION", f.location))
                                        && (f.sourceId == null
                                                || scope.canRead(f.sourceType, f.sourceId)))
                .toList();
    }

    public List<Revision> history(UUID id) {
        get(id, false);
        return db.query(
                "select version,action,created_at,created_by,id from project.revision where doc_id=? order by version desc",
                (r, n) ->
                        new Revision(
                                r.getInt(1),
                                r.getString(2),
                                r.getObject(3, OffsetDateTime.class),
                                r.getObject(4, UUID.class),
                                r.getObject(5, UUID.class)),
                id);
    }

    public UUID save(ProjectFile f, String action, UUID op, Object request, CurrentUser user) {
        var at = now();
        UUID by = user == null ? null : user.id();
        int prev = f.version++;
        if (prev < 0) {
            if (!writable(f)) throw hidden();
            db.update(
                    "insert into project.project(id,created_at,created_by,updated_at,updated_by,doc_no,owner_org_id,specialty_code,domain_code,source_type,source_id,source_version,equipment_id,location_id,status,payload,approval_id) values(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?::jsonb,?)",
                    f.id,
                    at,
                    by,
                    at,
                    by,
                    f.number,
                    f.owner,
                    f.specialty,
                    f.domain,
                    f.sourceType,
                    f.sourceId,
                    f.sourceVersion,
                    f.equipment,
                    f.location,
                    f.status,
                    encode(f),
                    f.approval);
        } else
            expect(
                    db.update(
                                    "update project.project set updated_at=?,updated_by=?,version=?,status=?,payload=?::jsonb,approval_id=? where id=? and version=?",
                                    at,
                                    by,
                                    f.version,
                                    f.status,
                                    encode(f),
                                    f.approval,
                                    f.id,
                                    prev)
                            == 1);
        if (user != null) scope.requireWrite(DOC, f.id);
        UUID revision =
                db.queryForObject(
                        "insert into project.revision(created_at,created_by,device_id,doc_id,version,action,op_id,request,snapshot) values(?,?,?,?,?,?,?,?::jsonb,?::jsonb) returning id",
                        UUID.class,
                        at,
                        by,
                        user == null ? null : user.deviceId(),
                        f.id,
                        f.version,
                        action,
                        op,
                        encode(request),
                        encode(f));
        trace(f.id, action, by);
        return revision;
    }

    public void trace(UUID id, String action, UUID by) {
        expect(
                audit.log(
                                new AuditCommand(
                                        "BUSINESS",
                                        "project." + action,
                                        "project",
                                        DOC,
                                        id,
                                        by,
                                        null,
                                        "单据办理",
                                        Map.of("action", action)))
                        != null);
    }

    public UUID start(
            String type,
            UUID id,
            String no,
            String title,
            String gate,
            String rule,
            UUID pin,
            Map<String, Object> facts,
            UUID applicant) {
        var flow =
                rules.evaluateAndLog(rule, pin, new Facts(facts), type, id)
                        .outputs()
                        .get("flowCode");
        expect(flow instanceof String && !flow.toString().isBlank());
        var instance =
                approvals
                        .getObject()
                        .start(
                                new StartApproval(
                                        type,
                                        id,
                                        no,
                                        title,
                                        gate,
                                        flow.toString(),
                                        facts,
                                        applicant));
        expect(instance != null);
        return instance;
    }

    public void notice(ProjectFile f, String event) {
        notices.publishEvent(new NotifyEventCommand(ids.newId(), event, Map.of(), DOC, f.id));
    }

    public boolean hasExternal(String right) {
        return rights.has(actor().id(), right);
    }
}
