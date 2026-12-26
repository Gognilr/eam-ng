package com.plant.eam.asset.app;

import com.plant.eam.asset.api.*;
import com.plant.eam.authz.api.*;
import com.plant.eam.common.*;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.*;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Service
@NoDataScope(reason = "Q-566/579：详情固定id及READ复核；列表count/page均在SQL按当前同grant三维及平台参与人过滤，首尾复核")
public class EquipmentChangeQueryService implements EquipmentChangeQueryApi {
    private final JdbcTemplate jdbc;
    private final PermissionApi permissions;
    private final UserScopeApi scopes;
    private final List<DocScopeApi> owners;
    private final ObjectMapper mapper;
    private final EquipmentChangeActions actions;
    // hardcode-ok: 04分页协议固定最大页大小。
    private static final int SIZE_LIMIT = 500;

    public EquipmentChangeQueryService(
            JdbcTemplate jdbc,
            PermissionApi permissions,
            UserScopeApi scopes,
            List<DocScopeApi> owners,
            ObjectMapper mapper,
            EquipmentChangeActions actions) {
        this.jdbc = jdbc;
        this.permissions = permissions;
        this.scopes = scopes;
        this.owners = List.copyOf(owners);
        this.mapper = mapper;
        this.actions = actions;
    }

    @Override
    @Transactional(readOnly = true)
    public com.plant.eam.common.PageResult<EquipmentChangeRef> list(int page, int size) {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        UUID actor = identity(auth);
        permission(actor);
        if (page < 1 || size < 1 || size > SIZE_LIMIT)
            throw new BizException(CommonErrors.BAD_REQUEST);
        var before = listScope(auth);
        String grants = before.scopeGrantsJson();
        String participants = mapper.writeValueAsString(before.participantDocIds());
        long total = count(grants, participants);
        var ids = pageIds(grants, participants, page, size);
        var result = new ArrayList<EquipmentChangeRef>();
        for (UUID id : ids) result.add(get(id));
        if (!ids.equals(pageIds(grants, participants, page, size))
                || total != count(grants, participants)) throw missing();
        for (var item : result) {
            if (!item.equals(available(application(item.id()), actor))) throw missing();
        }
        var after = listScope(auth);
        if (!grants.equals(after.scopeGrantsJson())
                || !before.participantDocIds().equals(after.participantDocIds())) throw missing();
        identity(auth);
        permission(actor);
        return new com.plant.eam.common.PageResult<>(result, total, page, size);
    }

    private ScopeFilter listScope(Authentication auth) {
        UUID actor = identity(auth);
        permission(actor);
        if (owners.stream().filter(owner -> "EQUIP_CHANGE".equals(owner.docType())).count() != 1)
            throw denied();
        var scope = scopes.scopeOf(actor, "EQUIP_CHANGE", false);
        identity(auth);
        if (scope == null
                || !actor.equals(scope.userId())
                || !"EQUIP_CHANGE".equals(scope.docType())) throw denied();
        return scope;
    }

    private long count(String grants, String participants) {
        return jdbc.queryForObject(
                """
                select count(*) from asset.equipment_change c
                where jsonb_exists(cast(? as jsonb),cast(c.id as text))
                  or exists(select 1 from jsonb_to_recordset(cast(? as jsonb))
                    as g(all_organizations boolean,org_ids jsonb,all_specialties boolean,specialty_codes jsonb,all_domains boolean,domain_codes jsonb)
                    where (g.all_organizations or jsonb_exists(g.org_ids,cast(c.owner_org_id as text)))
                      and (g.all_specialties or jsonb_exists(g.specialty_codes,c.specialty_code))
                      and (g.all_domains or jsonb_exists(g.domain_codes,c.domain_code)))
                """,
                Long.class,
                participants,
                grants);
    }

    private List<UUID> pageIds(String grants, String participants, int page, int size) {
        return jdbc.queryForList(
                """
                select c.id from asset.equipment_change c
                where jsonb_exists(cast(? as jsonb),cast(c.id as text))
                  or exists(select 1 from jsonb_to_recordset(cast(? as jsonb))
                    as g(all_organizations boolean,org_ids jsonb,all_specialties boolean,specialty_codes jsonb,all_domains boolean,domain_codes jsonb)
                    where (g.all_organizations or jsonb_exists(g.org_ids,cast(c.owner_org_id as text)))
                      and (g.all_specialties or jsonb_exists(g.specialty_codes,c.specialty_code))
                      and (g.all_domains or jsonb_exists(g.domain_codes,c.domain_code)))
                order by c.doc_no,c.id limit ? offset ?
                """,
                UUID.class,
                participants,
                grants,
                size,
                ((long) page - 1) * size);
    }

    @Override
    @Transactional(readOnly = true)
    public EquipmentChangeRef get(UUID changeId) {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        var actor = identity(auth);
        var parent = require(auth, changeId);
        var before = application(changeId);
        if (!parent.equals(require(auth, changeId)) || !before.equals(application(changeId)))
            throw missing();
        if (!parent.equals(require(auth, changeId))) throw missing();
        return available(before, actor);
    }

    private EquipmentChangeRef available(EquipmentChangeRef change, UUID actor) {
        var choices = actions.actions(actor, change);
        if (EquipmentReplacementService.linked(jdbc, change.id())) {
            choices =
                    choices.stream()
                            .filter(a -> !a.code().equals("execute"))
                            .collect(java.util.stream.Collectors.toCollection(ArrayList::new));
            choices.add(
                    new com.plant.eam.lifecycle.api.ActionInfo(
                            "replacement", "换装", "查看关联换装", false));
        }
        return change.withActions(choices);
    }

    private JsonNode require(Authentication expected, UUID id) {
        UUID actor = identity(expected);
        permission(actor);
        if (id == null) throw missing();
        var ownership =
                owners.stream().filter(owner -> "EQUIP_CHANGE".equals(owner.docType())).toList();
        if (ownership.size() != 1) throw denied();
        var before = scopes.scopeOf(actor, "EQUIP_CHANGE", false);
        var document = ownership.getFirst().scopeOf(id).orElseThrow(this::missing);
        var after = scopes.scopeOf(actor, "EQUIP_CHANGE", false);
        for (var scope : Arrays.asList(before, after)) {
            if (scope == null
                    || !actor.equals(scope.userId())
                    || !"EQUIP_CHANGE".equals(scope.docType())) throw denied();
            if (!scope.includesDocument(id, document, false)) throw missing();
        }
        var parent =
                jdbc.query(
                        "select to_jsonb(e) from asset.equipment_change e where id=?",
                        (rs, n) -> mapper.readTree(rs.getString(1)),
                        id);
        if (parent.size() != 1) throw missing();
        var row = parent.getFirst();
        var actual =
                new DocumentScope(
                        Set.of(UUID.fromString(row.path("owner_org_id").asString())),
                        row.path("specialty_code").asString(),
                        row.path("domain_code").asString(),
                        true,
                        true,
                        true);
        if (!actual.equals(document)) throw missing();
        permission(actor);
        identity(expected);
        return parent.getFirst();
    }

    private EquipmentChangeRef application(UUID id) {
        var result =
                jdbc.query(
                        "select * from asset.equipment_change where id=?",
                        (rs, n) ->
                                new EquipmentChangeRef(
                                        rs.getObject("id", UUID.class),
                                        rs.getObject("created_at", OffsetDateTime.class),
                                        rs.getObject("created_by", UUID.class),
                                        rs.getObject("updated_at", OffsetDateTime.class),
                                        rs.getObject("updated_by", UUID.class),
                                        rs.getInt("version"),
                                        rs.getString("doc_no"),
                                        rs.getString("status"),
                                        rs.getString("change_type"),
                                        rs.getObject("equipment_id", UUID.class),
                                        rs.getString("equipment_code"),
                                        rs.getString("equipment_name"),
                                        rs.getObject("from_location_id", UUID.class),
                                        rs.getObject("to_location_id", UUID.class),
                                        rs.getObject("from_owner_org_id", UUID.class),
                                        rs.getObject("to_owner_org_id", UUID.class),
                                        rs.getObject("owner_org_id", UUID.class),
                                        rs.getString("specialty_code"),
                                        rs.getString("domain_code"),
                                        rs.getString("status_before"),
                                        rs.getString("status_after"),
                                        rs.getString("reason"),
                                        rs.getObject("planned_at", LocalDate.class),
                                        rs.getObject("executed_at", OffsetDateTime.class),
                                        rs.getObject("applicant_id", UUID.class),
                                        rs.getString("applicant_name"),
                                        rs.getObject("applicant_org_id", UUID.class),
                                        rs.getString("rule_versions") == null
                                                ? null
                                                : mapper.readTree(rs.getString("rule_versions")),
                                        rs.getString("source_doc_type"),
                                        rs.getObject("source_doc_id", UUID.class),
                                        List.of()),
                        id);
        if (result.size() != 1) throw missing();
        return result.getFirst();
    }

    private UUID identity(Authentication expected) {
        if (expected == null
                || SecurityContextHolder.getContext().getAuthentication() != expected
                || !expected.isAuthenticated()
                || !(expected.getPrincipal() instanceof UserPrincipal user)) throw denied();
        return user.userId();
    }

    private void permission(UUID actor) {
        if (!permissions.has(actor, "asset:change:view")) throw denied();
    }

    private BizException denied() {
        return new BizException(CommonErrors.ACCESS_DENIED);
    }

    private BizException missing() {
        return new BizException(CommonErrors.NOT_FOUND);
    }
}
