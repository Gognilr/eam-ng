package com.plant.eam.knowledge.app;

import com.plant.eam.approval.api.*;
import com.plant.eam.audit.api.*;
import com.plant.eam.authz.api.*;
import com.plant.eam.common.*;
import com.plant.eam.common.security.*;
import com.plant.eam.config.api.*;
import com.plant.eam.iam.api.*;
import com.plant.eam.knowledge.domain.DrawingPolicy;
import com.plant.eam.notify.api.*;
import com.plant.eam.org.api.*;
import com.plant.eam.rule.api.*;
import com.plant.eam.search.api.*;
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
public class DrawingAccess
        implements DocScopeApi,
                com.plant.eam.file.spi.PrivateFileOwnerProvider,
                com.plant.eam.search.spi.BatchSearchSourceProvider {
    private final JdbcTemplate db;
    private final ObjectProvider<LibraryAccess> gate;
    private final ObjectProvider<PermissionApi> rights;
    private final ObjectProvider<DataScopeChecker> access;

    private final ObjectProvider<ApprovalQueryApi> approvals;
    private final ObjectProvider<UserScopeApi> scopes;
    private final ObjectProvider<UserQueryApi> users;
    private final ObjectProvider<OrgQueryApi> org;

    public DrawingAccess(
            JdbcTemplate db,
            ObjectProvider<LibraryAccess> gate,
            ObjectProvider<PermissionApi> rights,
            ObjectProvider<DataScopeChecker> access,
            ObjectProvider<ApprovalQueryApi> approvals,
            ObjectProvider<UserScopeApi> scopes,
            ObjectProvider<UserQueryApi> users,
            ObjectProvider<OrgQueryApi> org) {
        this.scopes = scopes;
        this.users = users;
        this.org = org;
        this.db = db;
        this.gate = gate;
        this.rights = rights;
        this.access = access;

        this.approvals = approvals;
    }

    public String docType() {
        return "DRAWING";
    }

    public Optional<DocumentScope> scopeOf(UUID id) {
        return db
                .query(
                        "select owner_org_id,specialty_code,domain_code from knowledge.drawing_version where id=?",
                        (r, n) ->
                                new DocumentScope(
                                        Set.of(r.getObject(1, UUID.class)),
                                        r.getString(2),
                                        r.getString(3),
                                        true,
                                        true,
                                        true),
                        id)
                .stream()
                .findFirst();
    }

    boolean allowed(UUID id, boolean history) {
        var who = gate.getObject().require("drawing:view");
        var person = users.getObject().user(who).filter(UserRef::active).orElse(null);
        if (person == null
                || person.orgUnitId() == null
                || person.personId() == null
                || person.restrictedOrgId() != null
                || !org.getObject()
                        .currentPostOrgUnitIds(person.personId())
                        .contains(person.orgUnitId())
                || !access.getObject().canRead(docType(), id)
                || scopeOf(id)
                        .filter(
                                scope ->
                                        scopes.getObject()
                                                .scopeOf(who, docType(), false)
                                                .includesDocument(null, scope, false))
                        .isEmpty()) return false;
        return db
                .query(
                        """
            select equipment_id,location_id,status,created_by from knowledge.drawing_version where id=?
            """,
                        (r, n) -> {
                            UUID location = r.getObject(2, UUID.class);
                            if (!gate.getObject().equipment(r.getObject(1, UUID.class))
                                    || location != null
                                            && (!rights.getObject().has(who, "asset:location:view")
                                                    || !access.getObject()
                                                            .canRead("ASSET_LOCATION", location)))
                                return false;
                            String state = r.getString(3);
                            boolean editing =
                                    history
                                            && gate.getObject().has("drawing:edit")
                                            && who.equals(r.getObject(4, UUID.class));
                            if (history && !editing && "PENDING_REVIEW".equals(state))
                                editing =
                                        approvals.getObject().todo(who).stream()
                                                .anyMatch(
                                                        t ->
                                                                docType().equals(t.docType())
                                                                        && id.equals(t.docId()));
                            return DrawingPolicy.visible(state, history, editing);
                        },
                        id)
                .stream()
                .anyMatch(Boolean.TRUE::equals);
    }

    public boolean canAccess(UUID user, UUID id) {
        return gate.getObject().actor().equals(user) && allowed(id, true);
    }

    public SearchGroup group() {
        return SearchGroup.DOCUMENT;
    }

    public Optional<String> detailRoute(UUID id) {
        return Optional.of("/knowledge/drawings/" + id);
    }

    List<SearchDocument> load(UUID id) {
        return db.query(
                """
            select v.id,v.title,d.drawing_no,v.tag,v.updated_at from knowledge.drawing_version v
            join knowledge.drawing d on d.current_version_id=v.id where v.status='EFFECTIVE' and (?::uuid is null or v.id=?)
            """,
                (r, n) ->
                        new SearchDocument(
                                docType(),
                                r.getObject(1, UUID.class),
                                r.getString(2),
                                r.getString(3) + " " + Objects.toString(r.getString(4), ""),
                                null,
                                null,
                                null,
                                "PUBLIC",
                                r.getObject(5, OffsetDateTime.class)),
                id,
                id);
    }

    public Collection<SearchDocument> documents() {
        if (!rights.getObject().has(gate.getObject().actor(), "sys:search:admin"))
            throw LibraryAccess.absent();
        return load(null);
    }

    public Map<UUID, SearchDocument> readableDocuments(UUID actor, Set<UUID> ids) {
        var result = new HashMap<UUID, SearchDocument>();
        if (gate.getObject().actor().equals(actor) && gate.getObject().has("drawing:view"))
            for (var id : ids) if (allowed(id, false)) load(id).forEach(row -> result.put(id, row));
        return result;
    }
}
