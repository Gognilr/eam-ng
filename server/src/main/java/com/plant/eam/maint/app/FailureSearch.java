package com.plant.eam.maint.app;

import static com.plant.eam.maint.app.WorkOrderService.*;

import com.plant.eam.authz.api.*;
import com.plant.eam.common.security.*;
import com.plant.eam.search.api.*;
import com.plant.eam.search.spi.BatchSearchSourceProvider;
import java.time.OffsetDateTime;
import java.util.*;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

/** P3 §6 一单一案。索引键和首层范围均为原 WO，检索命中还要核发布状态和实时来源。 */
@Component
@NoDataScope(reason = "仅管理员可重建已发布案例快照。检索再次核对案例查看、工单、实物、位置与原账号")
class FailureSearch implements BatchSearchSourceProvider {
    private final JdbcTemplate db;
    private final PermissionApi rights;
    private final DataScopeChecker access;

    FailureSearch(JdbcTemplate db, PermissionApi rights, DataScopeChecker access) {
        this.db = db;
        this.rights = rights;
        this.access = access;
    }

    public String docType() {
        return "WO";
    }

    public SearchGroup group() {
        return SearchGroup.RECORD;
    }

    public Optional<String> detailRoute(UUID id) {
        return Optional.ofNullable(id).map(key -> "/maint/failures/source/" + key);
    }

    private boolean authorized(UUID id, String permission) {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        return auth != null
                && auth.isAuthenticated()
                && auth.getPrincipal() instanceof UserPrincipal u
                && !u.mustChangePassword()
                && u.userId().equals(id)
                && rights.has(id, permission);
    }

    private boolean viewer(UUID actor) {
        return authorized(actor, "maint:case:view")
                && authorized(actor, "maint:wo:view")
                && authorized(actor, "asset:equipment:view")
                && authorized(actor, "asset:location:view");
    }

    public Collection<SearchDocument> documents() {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null
                || !(auth.getPrincipal() instanceof UserPrincipal u)
                || !authorized(u.userId(), "sys:search:admin")) throw denied();
        var entries = load(null, null);
        if (!authorized(u.userId(), "sys:search:admin")) throw denied();
        return entries;
    }

    public Map<UUID, SearchDocument> readableDocuments(UUID actor, Set<UUID> ids) {
        if (ids.isEmpty() || !viewer(actor)) return Map.of();
        var result = load(actor, ids);
        if (!viewer(actor)) return Map.of();
        return result.stream().collect(Collectors.toUnmodifiableMap(SearchDocument::docId, v -> v));
    }

    private List<SearchDocument> load(UUID actor, Set<UUID> ids) {
        String keys =
                ids == null
                        ? "{}"
                        : ids.stream()
                                .map(UUID::toString)
                                .collect(Collectors.joining(",", "{", "}"));
        return db
                .query(
                        """
                select c.source_wo_id,c.title,c.updated_at,w.owner_org_id,w.specialty_code,w.domain_code,
                    c.equipment_id,w.location_id,concat_ws(' ',c.phenomenon,c.cause,c.measure,
                    w.fault_part_name,array_to_string(c.tags,' ')) as body
                from maint.fault_case c join maint.work_order w on w.id=c.source_wo_id
                where c.status='APPROVED' and w.status='CLOSED' and c.equipment_id=w.equipment_id
                  and (? or w.id=any(cast(? as uuid[]))) order by w.id
                """,
                        (r, n) -> {
                            var key = r.getObject("source_wo_id", UUID.class);
                            if (actor != null
                                    && (!access.canRead("WO", key)
                                            || !access.canRead(
                                                    "EQUIPMENT",
                                                    r.getObject("equipment_id", UUID.class))
                                            || !access.canRead(
                                                    "ASSET_LOCATION",
                                                    r.getObject("location_id", UUID.class))))
                                return null;
                            return new SearchDocument(
                                    "WO",
                                    key,
                                    r.getString("title"),
                                    r.getString("body"),
                                    r.getObject("owner_org_id", UUID.class),
                                    r.getString("specialty_code"),
                                    r.getString("domain_code"),
                                    "SCOPED",
                                    r.getObject("updated_at", OffsetDateTime.class));
                        },
                        ids == null,
                        keys)
                .stream()
                .filter(Objects::nonNull)
                .toList();
    }
}
