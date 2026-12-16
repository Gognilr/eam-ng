package com.plant.eam.asset.app;

import com.plant.eam.authz.api.PermissionApi;
import com.plant.eam.authz.api.UserScopeApi;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.*;
import com.plant.eam.search.api.SearchDocument;
import com.plant.eam.search.api.SearchGroup;
import com.plant.eam.search.spi.BatchSearchSourceProvider;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.*;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

/** B01 §3.2、P3 §6：只索引编码、在装位号和名称，检索可见性与台账同口径。 */
@Component
class EquipmentSearchSource implements BatchSearchSourceProvider {
    private static final String TYPE = "EQUIPMENT";
    private final JdbcTemplate jdbc;
    private final PermissionApi permissions;
    private final UserScopeApi scopes;
    private final List<DocScopeApi> ownership;

    EquipmentSearchSource(
            JdbcTemplate jdbc,
            PermissionApi permissions,
            UserScopeApi scopes,
            List<DocScopeApi> ownership) {
        this.jdbc = jdbc;
        this.permissions = permissions;
        this.scopes = scopes;
        this.ownership = List.copyOf(ownership);
    }

    @Override
    public String docType() {
        return TYPE;
    }

    @Override
    public SearchGroup group() {
        return SearchGroup.EQUIPMENT;
    }

    @Override
    public Optional<String> detailRoute(UUID docId) {
        return Optional.ofNullable(docId).map(id -> "/asset/equipments/" + id);
    }

    @Override
    public Collection<SearchDocument> documents() {
        UUID actor = actor();
        if (!authorized(actor, "sys:search:admin"))
            throw new BizException(CommonErrors.ACCESS_DENIED);
        // 全局快照只供重建，不是当前用户的查询结果。重建者不因持有管理权限而获得设备查看权限。
        var documents =
                jdbc.query(
                        """
                select id,equip_code,name,location_id,tag_no,owner_org_id,specialty_code,domain_code,
                       coalesce(updated_at,created_at) as changed_at
                from asset.equipment order by id
                """,
                        EquipmentSearchSource::document);
        if (!authorized(actor, "sys:search:admin"))
            throw new BizException(CommonErrors.ACCESS_DENIED);
        return documents;
    }

    @Override
    public Map<UUID, SearchDocument> readableDocuments(UUID actorId, Set<UUID> docIds) {
        if (docIds.isEmpty()) return Map.of();
        var before = readScope(actorId);
        if (before == null || before.grants().isEmpty()) return Map.of();
        // 不能仅凭参与者身份读取台账，也不能将不同授权的属地、专业和资产域拼接。
        var ids = docIds.stream().map(UUID::toString).collect(Collectors.joining(",", "{", "}"));
        var rows =
                jdbc.query(
                        """
                select e.id,e.equip_code,e.name,e.location_id,e.tag_no,e.owner_org_id,e.specialty_code,e.domain_code,
                       coalesce(e.updated_at,e.created_at) as changed_at
                from asset.equipment e
                where e.id=any(?::uuid[])
                  and exists(select 1 from jsonb_to_recordset(cast(? as jsonb))
                    as g(all_organizations boolean,org_ids jsonb,all_specialties boolean,specialty_codes jsonb,all_domains boolean,domain_codes jsonb)
                    where (g.all_organizations or jsonb_exists(g.org_ids,cast(e.owner_org_id as text)))
                      and (g.all_specialties or jsonb_exists(g.specialty_codes,e.specialty_code))
                      and (g.all_domains or jsonb_exists(g.domain_codes,e.domain_code)))
                """,
                        EquipmentSearchSource::document,
                        ids,
                        before.scopeGrantsJson());
        var after = readScope(actorId);
        if (after == null
                || !before.grants().equals(after.grants())
                || !before.participantDocIds().equals(after.participantDocIds())) return Map.of();
        return rows.stream()
                .collect(Collectors.toUnmodifiableMap(SearchDocument::docId, row -> row));
    }

    private ScopeFilter readScope(UUID actorId) {
        if (actorId == null
                || !actorId.equals(actor())
                || ownership.stream().filter(p -> TYPE.equals(p.docType())).count() != 1)
            return null;
        var filter = scopes.scopeOf(actorId, TYPE, false);
        if (filter == null
                || !actorId.equals(filter.userId())
                || !TYPE.equals(filter.docType())
                || !authorized(actorId, "asset:equipment:view")) return null;
        return filter;
    }

    private boolean authorized(UUID actor, String permission) {
        return actor != null
                && actor.equals(actor())
                && permissions.has(actor, permission)
                && actor.equals(actor());
    }

    private UUID actor() {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null
                || !auth.isAuthenticated()
                || !(auth.getPrincipal() instanceof UserPrincipal user)) return null;
        return user.userId();
    }

    static SearchDocument document(ResultSet row, int index) throws SQLException {
        String name = row.getString("name");
        String tag =
                row.getObject("location_id", UUID.class) == null ? null : row.getString("tag_no");
        String title = tag == null || tag.isBlank() ? name : tag + " " + name;
        return new SearchDocument(
                TYPE,
                row.getObject("id", UUID.class),
                title,
                row.getString("equip_code") + " " + title,
                row.getObject("owner_org_id", UUID.class),
                row.getString("specialty_code"),
                row.getString("domain_code"),
                "SCOPED",
                row.getObject("changed_at", OffsetDateTime.class));
    }
}
