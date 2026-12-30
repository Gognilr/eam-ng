package com.plant.eam.hazard.app;

import com.plant.eam.authz.api.*;
import com.plant.eam.common.*;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.*;
import com.plant.eam.inspection.api.HazardOriginApi;
import java.util.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

@Component
@NoDataScope(reason = "隐患属地和责任单位由唯一归属接口解析，读取另核人、当前目标及来源")
class HazardAccess implements DocScopeApi {
    static final String DOC = "HAZARD",
            REPORT = "hazard:hazard:report",
            VIEW = "hazard:hazard:view";
    final JdbcTemplate db;
    private final ObjectProvider<PermissionApi> permissions;
    private final ObjectProvider<UserScopeApi> scopes;
    private final ObjectProvider<DataScopeChecker> checker;
    private final ObjectProvider<HazardOriginApi> terminal;

    HazardAccess(
            JdbcTemplate db,
            ObjectProvider<PermissionApi> permissions,
            ObjectProvider<UserScopeApi> scopes,
            ObjectProvider<DataScopeChecker> checker,
            ObjectProvider<HazardOriginApi> terminal) {
        this.db = db;
        this.permissions = permissions;
        this.scopes = scopes;
        this.checker = checker;
        this.terminal = terminal;
    }

    public String docType() {
        return DOC;
    }

    public Optional<DocumentScope> scopeOf(UUID id) {
        return db
                .query(
                        """
                select owner_org_id,resp_org_id from hazard.hazard where id=?
                """,
                        (r, n) -> {
                            var ids = new HashSet<UUID>();
                            ids.add(r.getObject(1, UUID.class));
                            if (r.getObject(2) != null) ids.add(r.getObject(2, UUID.class));
                            return new DocumentScope(ids, null, null, true, false, false);
                        },
                        id)
                .stream()
                .findFirst();
    }

    static BizException missing() {
        return new BizException(CommonErrors.NOT_FOUND);
    }

    static BizException denied() {
        return new BizException(CommonErrors.ACCESS_DENIED);
    }

    static BizException bad() {
        return new BizException(CommonErrors.BAD_REQUEST);
    }

    static BizException changed() {
        return new BizException(CommonErrors.VERSION_CONFLICT);
    }

    UserPrincipal actor(boolean mobile) {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null
                || !auth.isAuthenticated()
                || !(auth.getPrincipal() instanceof UserPrincipal u)
                || u.mustChangePassword()
                || u.personId() == null
                || u.orgUnitId() == null
                || (u.deviceId() != null) != mobile) throw denied();
        if (mobile) terminal.getObject().requireTerminal();
        return u;
    }

    UserPrincipal actorCurrent() {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        return actor(
                auth != null
                        && auth.getPrincipal() instanceof UserPrincipal p
                        && p.deviceId() != null);
    }

    boolean has(UserPrincipal p, String permission) {
        return permissions.getObject().has(p.userId(), permission);
    }

    boolean read(String type, UUID id) {
        return id == null || checker.getObject().canRead(type, id);
    }

    void write(UUID id) {
        checker.getObject().requireWrite(DOC, id);
    }

    boolean covers(UserPrincipal p, UUID owner, boolean write) {
        var scope = scopes.getObject().scopeOf(p.userId(), DOC, write);
        return p.userId().equals(scope.userId())
                && DOC.equals(scope.docType())
                && scope.includes(owner);
    }

    boolean visible(UserPrincipal u, UUID key) {
        if (!read(DOC, key)) return false;
        return db
                .query(
                        """
                select created_by,equipment_id,location_id,anomaly_id from hazard.hazard where id=?
                """,
                        (r, n) ->
                                (has(u, VIEW)
                                                || has(u, REPORT)
                                                        && u.userId()
                                                                .equals(r.getObject(1, UUID.class)))
                                        && read("EQUIPMENT", r.getObject(2, UUID.class))
                                        && read("ASSET_LOCATION", r.getObject(3, UUID.class))
                                        && (r.getObject(4) == null
                                                || has(u, "inspection:anomaly:view")
                                                        && read(
                                                                "INSP_ANOMALY",
                                                                r.getObject(4, UUID.class))
                                                        && terminal.getObject()
                                                                .visible(
                                                                        r.getObject(
                                                                                4, UUID.class))),
                        key)
                .stream()
                .findFirst()
                .orElse(false);
    }
}
