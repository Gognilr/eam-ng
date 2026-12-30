package com.plant.eam.asset.app;

import com.plant.eam.asset.api.*;
import com.plant.eam.authz.api.*;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.PageResult;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.*;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

@Service
@NoDataScope(reason = "Q-500/525：设备查询绑定当前同grant范围；facts绑定自有id，基础回执与原参数行前后复核，同一主体/范围不符拒绝")
public class EquipmentQueryService implements EquipmentApi, MaintenanceAssetApi {
    @Override
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public Optional<EquipmentRef> locked(UUID actor, UUID id) {
        if (!permissions.has(actor, "asset:equipment:view")) return Optional.empty();
        return jdbc
                .query("select * from asset.equipment where id=? for share", this::row, id)
                .stream()
                .filter(
                        e ->
                                scopes.scopeOf(actor, "EQUIPMENT", false)
                                        .includesDocument(id, owned(e), false))
                .findFirst();
    }

    @Override
    @Transactional(readOnly = true)
    public List<EquipmentRef> sameGroup(UUID equipmentId) {
        // 规格：B01第6节/Q-526，同组读取保留历史状态，仅返回当前READ可见设备。
        UUID actor = actor();
        var source = get(equipmentId);
        requireProvider(actor);
        var before = scope(actor);
        UUID group = groupOf(source.locationId());
        check(actor);
        var selected = groupMembers(group, equipmentId, before);
        unchanged(actor, before);
        for (var member : selected) {
            if (!member.equals(get(member.id()))) throw missing();
            check(actor);
        }
        if (!source.equals(get(equipmentId))) throw missing();
        if (!Objects.equals(group, groupOf(source.locationId()))) throw missing();
        if (!selected.equals(groupMembers(group, equipmentId, before))) throw missing();
        requireProvider(actor);
        unchanged(actor, before);
        return List.copyOf(selected);
    }

    private UUID groupOf(UUID locationId) {
        if (locationId == null) return null;
        var groups =
                jdbc.queryForList(
                        "select position_group_id from asset.location where id=?",
                        UUID.class,
                        locationId);
        if (groups.size() != 1) throw missing();
        return groups.getFirst();
    }

    private List<EquipmentRef> groupMembers(UUID group, UUID source, ScopeFilter scope) {
        if (group == null) return List.of();
        return jdbc.query(
                """
                select e.* from asset.equipment e
                join asset.location l on l.id=e.location_id
                where l.position_group_id=? and e.id<>?
                and exists(select 1 from jsonb_to_recordset(cast(? as jsonb))
                  as g(all_organizations boolean,org_ids jsonb,all_specialties boolean,specialty_codes jsonb,all_domains boolean,domain_codes jsonb)
                  where (g.all_organizations or jsonb_exists(g.org_ids,cast(e.owner_org_id as text)))
                    and (g.all_specialties or jsonb_exists(g.specialty_codes,e.specialty_code))
                    and (g.all_domains or jsonb_exists(g.domain_codes,e.domain_code)))
                order by e.equip_code,e.id
                """,
                this::row,
                group,
                source,
                scope.scopeGrantsJson());
    }

    @Override
    @Transactional(readOnly = true)
    public EquipmentFacts facts(UUID id) {
        UUID actor = actor();
        var before = get(id);
        check(actor);
        var selected = factsRow(id);
        check(actor);
        var after = get(id);
        check(actor);
        if (!before.equals(after) || !selected.equipment().equals(after)) throw missing();
        if (!selected.equals(factsRow(id))) throw missing();
        check(actor);
        if (!selected.equipment().equals(get(id))) throw missing();
        check(actor);
        return selected;
    }

    private EquipmentFacts factsRow(UUID id) {
        var values =
                jdbc.query(
                        "select * from asset.equipment where id=?",
                        (rs, n) -> {
                            var core = row(rs, n);
                            String json = rs.getString("attrs");
                            return new EquipmentFacts(
                                    core.id(),
                                    core.equipCode(),
                                    core.name(),
                                    core.tagNo(),
                                    core.locationId(),
                                    core.classId(),
                                    core.specialtyCode(),
                                    core.domainCode(),
                                    core.ownerOrgId(),
                                    core.unitId(),
                                    core.useStatus(),
                                    core.techStatus(),
                                    core.criticality(),
                                    core.specialEquipment(),
                                    core.usageBlocked(),
                                    core.version(),
                                    rs.getObject("manufacturer_id", UUID.class),
                                    rs.getObject("model_id", UUID.class),
                                    rs.getObject("attr_version_id", UUID.class),
                                    json == null ? null : mapper.readTree(json));
                        },
                        id);
        if (values.size() != 1) throw missing();
        var result = values.getFirst();
        if (!id.equals(result.id())) throw denied();
        return result;
    }

    private final ObjectMapper mapper;
    private final JdbcTemplate jdbc;
    private final PermissionApi permissions;
    private final UserScopeApi scopes;
    private final DataScopeChecker access;
    private final List<DocScopeApi> ownership;
    // hardcode-ok: 04分页协议固定上限，不是设备业务策略。
    private static final int SIZE_LIMIT = 500;

    public EquipmentQueryService(
            JdbcTemplate jdbc,
            PermissionApi permissions,
            UserScopeApi scopes,
            DataScopeChecker access,
            List<DocScopeApi> ownership,
            ObjectMapper mapper) {
        this.jdbc = Objects.requireNonNull(jdbc);
        this.permissions = Objects.requireNonNull(permissions);
        this.scopes = Objects.requireNonNull(scopes);
        this.access = Objects.requireNonNull(access);
        this.ownership = List.copyOf(ownership);
        this.mapper = Objects.requireNonNull(mapper);
    }

    @Override
    @Transactional(readOnly = true)
    public PageResult<EquipmentRef> list(int page, int size) {
        UUID actor = actor();
        check(actor);
        if (page < 1 || size < 1 || size > SIZE_LIMIT)
            throw new BizException(CommonErrors.BAD_REQUEST);
        requireProvider(actor);
        var before = scope(actor);
        String grants = before.scopeGrantsJson();
        Long total =
                jdbc.queryForObject(
                        """
                select count(*) from asset.equipment e
                where exists(select 1 from jsonb_to_recordset(cast(? as jsonb))
                  as g(all_organizations boolean,org_ids jsonb,all_specialties boolean,specialty_codes jsonb,all_domains boolean,domain_codes jsonb)
                  where (g.all_organizations or jsonb_exists(g.org_ids,cast(e.owner_org_id as text)))
                    and (g.all_specialties or jsonb_exists(g.specialty_codes,e.specialty_code))
                    and (g.all_domains or jsonb_exists(g.domain_codes,e.domain_code)))
                """,
                        Long.class,
                        grants);
        unchanged(actor, before);
        var rows =
                jdbc.query(
                        """
                select e.* from asset.equipment e
                where exists(select 1 from jsonb_to_recordset(cast(? as jsonb))
                  as g(all_organizations boolean,org_ids jsonb,all_specialties boolean,specialty_codes jsonb,all_domains boolean,domain_codes jsonb)
                  where (g.all_organizations or jsonb_exists(g.org_ids,cast(e.owner_org_id as text)))
                    and (g.all_specialties or jsonb_exists(g.specialty_codes,e.specialty_code))
                    and (g.all_domains or jsonb_exists(g.domain_codes,e.domain_code)))
                order by e.equip_code,e.id limit ? offset ?
                """,
                        this::row,
                        grants,
                        size,
                        ((long) page - 1) * size);
        unchanged(actor, before);
        if (total == null || total < rows.size()) throw denied();
        for (var row : rows) {
            if (!before.includesDocument(row.id(), owned(row), false)) throw missing();
            access.requireRead("EQUIPMENT", row.id());
            check(actor);
        }
        requireProvider(actor);
        unchanged(actor, before);
        return new PageResult<>(rows, total, page, size);
    }

    private void requireProvider(UUID actor) {
        int matches = 0;
        for (var provider : ownership) {
            if ("EQUIPMENT".equals(provider.docType())) matches++;
            check(actor);
        }
        if (matches != 1) throw denied();
    }

    private void unchanged(UUID actor, ScopeFilter before) {
        var after = scope(actor);
        if (!before.scopeGrantsJson().equals(after.scopeGrantsJson())
                || !before.participantDocIds().equals(after.participantDocIds())) throw missing();
        check(actor);
    }

    private DocumentScope owned(EquipmentRef row) {
        return new DocumentScope(
                row.ownerOrgId() == null ? Set.of() : Set.of(row.ownerOrgId()),
                row.specialtyCode(),
                row.domainCode(),
                true,
                true,
                true);
    }

    private EquipmentRef row(ResultSet rs, int n) throws SQLException {
        return new EquipmentRef(
                rs.getObject("id", UUID.class),
                rs.getString("equip_code"),
                rs.getString("name"),
                rs.getString("tag_no"),
                rs.getObject("location_id", UUID.class),
                rs.getObject("class_id", UUID.class),
                rs.getString("specialty_code"),
                rs.getString("domain_code"),
                rs.getObject("owner_org_id", UUID.class),
                rs.getObject("unit_id", UUID.class),
                rs.getString("use_status"),
                rs.getString("tech_status"),
                rs.getString("criticality"),
                rs.getBoolean("special_equipment"),
                rs.getBoolean("usage_blocked"),
                rs.getInt("version"),
                List.of());
    }

    @Override
    @Transactional(readOnly = true)
    public EquipmentRef get(UUID id) {
        UUID actor = actor();
        check(actor);
        if (id == null) throw missing();
        var scope = scope(actor);
        access.requireRead("EQUIPMENT", id);
        check(actor);
        var rows =
                jdbc.query(
                        """
                select e.* from asset.equipment e where e.id=?
                and exists(select 1 from jsonb_to_recordset(cast(? as jsonb))
                  as g(all_organizations boolean,org_ids jsonb,all_specialties boolean,specialty_codes jsonb,all_domains boolean,domain_codes jsonb)
                  where (g.all_organizations or jsonb_exists(g.org_ids,cast(e.owner_org_id as text)))
                    and (g.all_specialties or jsonb_exists(g.specialty_codes,e.specialty_code))
                    and (g.all_domains or jsonb_exists(g.domain_codes,e.domain_code)))
                """,
                        (rs, n) ->
                                new EquipmentRef(
                                        rs.getObject("id", UUID.class),
                                        rs.getString("equip_code"),
                                        rs.getString("name"),
                                        rs.getString("tag_no"),
                                        rs.getObject("location_id", UUID.class),
                                        rs.getObject("class_id", UUID.class),
                                        rs.getString("specialty_code"),
                                        rs.getString("domain_code"),
                                        rs.getObject("owner_org_id", UUID.class),
                                        rs.getObject("unit_id", UUID.class),
                                        rs.getString("use_status"),
                                        rs.getString("tech_status"),
                                        rs.getString("criticality"),
                                        rs.getBoolean("special_equipment"),
                                        rs.getBoolean("usage_blocked"),
                                        rs.getInt("version"),
                                        List.of()),
                        id,
                        scope.scopeGrantsJson());
        check(actor);
        if (rows.size() != 1) throw missing();
        var row = rows.getFirst();
        if (!id.equals(row.id())) throw denied();
        var owned =
                new DocumentScope(
                        row.ownerOrgId() == null ? Set.of() : Set.of(row.ownerOrgId()),
                        row.specialtyCode(),
                        row.domainCode(),
                        true,
                        true,
                        true);
        if (!scope(actor).includesDocument(id, owned, false)) throw missing();
        access.requireRead("EQUIPMENT", id);
        check(actor);
        if (!scope(actor).includesDocument(id, owned, false)) throw missing();
        check(actor);
        return row;
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<EquipmentRef> byCode(String equipCode) {
        UUID actor = actor();
        check(actor);
        if (equipCode == null || equipCode.isBlank())
            throw new BizException(CommonErrors.BAD_REQUEST);
        requireProvider(actor);
        var before = scope(actor);
        var ids =
                jdbc.queryForList(
                        "select id from asset.equipment where equip_code=?", UUID.class, equipCode);
        var result = located(actor, before, ids);
        if (result.isPresent() && !equipCode.equals(result.get().equipCode())) throw missing();
        return result;
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<EquipmentRef> installedAt(UUID locationId) {
        UUID actor = actor();
        check(actor);
        if (locationId == null) throw new BizException(CommonErrors.BAD_REQUEST);
        requireProvider(actor);
        var before = scope(actor);
        var ids =
                jdbc.queryForList(
                        "select id from asset.equipment where location_id=?",
                        UUID.class,
                        locationId);
        var result = located(actor, before, ids);
        if (result.isPresent() && !locationId.equals(result.get().locationId())) throw missing();
        return result;
    }

    private Optional<EquipmentRef> located(UUID actor, ScopeFilter before, List<UUID> ids) {
        unchanged(actor, before);
        if (ids.size() > 1) throw denied();
        var result =
                ids.isEmpty() ? Optional.<EquipmentRef>empty() : Optional.of(get(ids.getFirst()));
        requireProvider(actor);
        unchanged(actor, before);
        return result;
    }

    private ScopeFilter scope(UUID actor) {
        var result = scopes.scopeOf(actor, "EQUIPMENT", false);
        check(actor);
        if (result == null
                || !actor.equals(result.userId())
                || !"EQUIPMENT".equals(result.docType())) throw denied();
        return result;
    }

    private void check(UUID actor) {
        if (!actor.equals(actor())) throw denied();
        if (!permissions.has(actor, "asset:equipment:view")) throw denied();
        if (!actor.equals(actor())) throw denied();
    }

    private UUID actor() {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null
                || !auth.isAuthenticated()
                || !(auth.getPrincipal() instanceof UserPrincipal p)
                || p.userId() == null) throw new BizException(CommonErrors.AUTHENTICATION_REQUIRED);
        return p.userId();
    }

    private BizException missing() {
        return new BizException(CommonErrors.NOT_FOUND);
    }

    private BizException denied() {
        return new BizException(CommonErrors.ACCESS_DENIED);
    }
}
