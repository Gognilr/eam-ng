package com.plant.eam.asset.app;

import com.plant.eam.asset.api.*;
import com.plant.eam.asset.api.EquipmentLedgerPage.LedgerItem;
import com.plant.eam.attr.api.EquipmentLedgerFieldsApi;
import com.plant.eam.attr.api.EquipmentLedgerFieldsApi.Catalog;
import com.plant.eam.authz.api.PermissionApi;
import com.plant.eam.authz.api.UserScopeApi;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.PageResult;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.*;
import com.plant.eam.rule.api.ConditionEvaluator;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** B01 §3.2 / 20 W02、W03：两种安装视图共用授权、实物身份和分页口径。 */
@Service
@Transactional(readOnly = true)
@NoDataScope(reason = "Q-432/440/502：SQL 分页前绑定各自 READ、设备同一三维授权；复核对象归属、授权和结果")
public class EquipmentLedgerQueryService {
    private static final int MAX_SIZE = 500; // hardcode-ok: 04 第 6 节分页上限
    private static final int MAX_QUERY = 200; // hardcode-ok: 与工作台检索输入上限一致
    private final JdbcTemplate jdbc;
    private final PermissionApi permissions;
    private final UserScopeApi scopes;
    private final List<DocScopeApi> owners;
    private final EquipmentApi equipment;
    private final EquipmentLedgerFieldsApi attributes;
    private final ConditionEvaluator rules;

    public EquipmentLedgerQueryService(
            JdbcTemplate jdbc,
            PermissionApi permissions,
            UserScopeApi scopes,
            List<DocScopeApi> owners,
            EquipmentApi equipment,
            EquipmentLedgerFieldsApi attributes,
            ConditionEvaluator rules) {
        this.jdbc = jdbc;
        this.permissions = permissions;
        this.scopes = scopes;
        this.owners = List.copyOf(owners);
        this.equipment = equipment;
        this.attributes = attributes;
        this.rules = rules;
    }

    public PageResult<EquipmentLedgerRef> ledger(
            String q, UUID locationId, UUID classId, boolean history, int page, int size) {
        var rows =
                read(
                                new Filter(term(q), locationId, classId, history, null, null),
                                page,
                                size,
                                null)
                        .rows();
        return new PageResult<>(
                rows.items().stream().map(Row::entry).toList(), rows.total(), page, size);
    }

    public EquipmentLedgerPage search(EquipmentLedgerSearch request) {
        if (request == null || request.classId() == null)
            throw new BizException(CommonErrors.BAD_REQUEST);
        int page = request.page() == null ? 1 : request.page();
        int size = request.size() == null ? 20 : request.size(); // hardcode-ok: 04 第 6 节分页默认值
        var filter =
                new Filter(
                        term(request.q()),
                        request.locationId(),
                        request.classId(),
                        false,
                        null,
                        null);
        var result = read(filter, page, size, request);
        var rows = result.rows();
        return new EquipmentLedgerPage(
                result.versionId(),
                result.parameters().fields(),
                rows.items().stream()
                        .map(row -> new LedgerItem(row.entry(), row.values()))
                        .toList(),
                rows.total(),
                page,
                size);
    }

    private static String term(String q) {
        String term = q == null ? "" : q.strip();
        if ((q != null && q.length() > MAX_QUERY) || term.indexOf('\0') >= 0)
            throw new BizException(CommonErrors.BAD_REQUEST);
        return term;
    }

    public PageResult<EquipmentInstallationSummary> installations(
            UUID id, UUID installationId, int page, int size) {
        if (id == null) throw missing();
        var rows =
                read(new Filter("", null, null, true, id, installationId), page, size, null).rows();
        return new PageResult<>(
                rows.items().stream().map(Row::installation).toList(), rows.total(), page, size);
    }

    private record Filter(
            String term,
            UUID locationId,
            UUID classId,
            boolean history,
            UUID equipmentId,
            UUID installationId) {}

    private record Row(
            EquipmentLedgerRef entry,
            UUID classId,
            OffsetDateTime createdAt,
            UUID sourceVersion,
            Map<String, String> values,
            String sortValues) {
        EquipmentInstallationSummary installation() {
            return new EquipmentInstallationSummary(
                    entry.installationId(),
                    entry.id(),
                    entry.locationId(),
                    entry.tagNo(),
                    entry.installedAt(),
                    entry.removedAt(),
                    createdAt);
        }
    }

    // 设备、位置、分类的可见性不可互相转授，也不能靠单据参与者身份扩展。
    private record ReadScope(
            DocScopeApi provider, List<ScopeGrant> grants, Set<UUID> participants, String json) {
        void require(UUID id) {
            var actual = provider.scopeOf(id).orElseThrow(EquipmentLedgerQueryService::missing);
            if (grants.stream().noneMatch(grant -> grant.includesDocument(actual))) throw missing();
        }
    }

    private record Access(
            ReadScope equipment, ReadScope locations, ReadScope classes, EquipmentRef parent) {}

    private ReadScope scope(UUID actor, String type, String permission) {
        var providers = owners.stream().filter(owner -> type.equals(owner.docType())).toList();
        if (providers.size() != 1 || !permissions.has(actor, permission)) throw denied();
        var scope = scopes.scopeOf(actor, type, false);
        if (scope == null || !actor.equals(scope.userId()) || !type.equals(scope.docType()))
            throw denied();
        return new ReadScope(
                providers.getFirst(),
                scope.grants(),
                scope.participantDocIds(),
                scope.scopeGrantsJson());
    }

    private Access access(Authentication auth, Filter filter) {
        if (auth == null
                || !auth.isAuthenticated()
                || !(auth.getPrincipal() instanceof UserPrincipal user)
                || user.userId() == null)
            throw new BizException(CommonErrors.AUTHENTICATION_REQUIRED);
        if (auth != SecurityContextHolder.getContext().getAuthentication()) throw denied();
        var actor = user.userId();
        var assets = scope(actor, "EQUIPMENT", "asset:equipment:view");
        var locations =
                filter.history() || filter.locationId() != null
                        ? scope(actor, "ASSET_LOCATION", "asset:location:view")
                        : null;
        var classes =
                filter.classId() == null ? null : scope(actor, "ASSET_CLASS", "asset:class:view");
        if (filter.locationId() != null) locations.require(filter.locationId());
        if (filter.classId() != null) classes.require(filter.classId());
        var parent = filter.equipmentId() == null ? null : equipment.get(filter.equipmentId());
        if (!permissions.has(actor, "asset:equipment:view")
                || (locations != null && !permissions.has(actor, "asset:location:view"))
                || (classes != null && !permissions.has(actor, "asset:class:view"))
                || auth != SecurityContextHolder.getContext().getAuthentication()) throw denied();
        return new Access(assets, locations, classes, parent);
    }

    private record Result(
            PageResult<Row> rows, UUID versionId, EquipmentLedgerParameters parameters) {}

    private Catalog catalog(UUID classId) {
        // hardcode-ok: 主数据标准 §5 第三级才是设备子类。已由 access 核对该对象 READ。
        if (!Boolean.TRUE.equals(
                jdbc.queryForObject(
                        "select exists(select 1 from asset.equip_class where id=? and level=3)",
                        Boolean.class,
                        classId))) throw new BizException(CommonErrors.BAD_REQUEST);
        return attributes.forClass(classId);
    }

    private Result read(Filter filter, int page, int size, EquipmentLedgerSearch request) {
        if (page < 1 || size < 1 || size > MAX_SIZE)
            throw new BizException(CommonErrors.BAD_REQUEST);
        var auth = SecurityContextHolder.getContext().getAuthentication();
        var before = access(auth, filter);
        var catalog = request == null ? null : catalog(filter.classId());
        var parameters =
                request == null ? null : EquipmentLedgerParameters.prepare(request, catalog, rules);
        var result = window(filter, before, page, size, parameters);
        var seen = new HashSet<UUID>();
        var positions = new HashSet<UUID>();
        var classes = new HashSet<UUID>();
        for (var row : result.items()) {
            var asset = row.entry();
            if (seen.add(asset.id())) before.equipment().require(asset.id());
            if (before.locations() != null && positions.add(asset.locationId()))
                before.locations().require(asset.locationId());
            if (before.classes() != null && classes.add(row.classId()))
                before.classes().require(row.classId());
        }
        // Q-527：即便空页也复核计数与父设备，不能在撤权或换装后返回旧窗口。
        if (!result.equals(window(filter, before, page, size, parameters))
                || (catalog != null && !catalog.equals(catalog(filter.classId())))
                || !before.equals(access(auth, filter))) throw missing();
        return new Result(result, catalog == null ? null : catalog.versionId(), parameters);
    }

    // 只沿可见节点递归；先按授权和条件求交集，再由同一批数据给出计数、稳定窗口（包括越界空页）。
    // P2 / P3：每个绑定分别带获准版本。只合并选中列，不把 attrs 或兼容版本清单带离数据库。
    // JSONB 标量保留数字、布尔比较语义。按每个排序项计算同值名次，再以名次数组依次排序，
    // 原台账、历史安装无绑定、不产生名次，继续按实物编码及原安装键分页。
    private PageResult<Row> window(
            Filter f, Access visible, int page, int size, EquipmentLedgerParameters parameters) {
        return jdbc.query(
                """
                with recursive criteria as (
                    select lower(?::text) as q, ?::uuid as root_location, ?::uuid as root_class,
                           ?::boolean as history, ?::uuid as equipment, ?::uuid as installation,
                           ?::boolean as custom
                ), bindings as materialized (
                    select * from jsonb_to_recordset(?::jsonb)
                    as p(field text,path text[],kind text,versions uuid[],choices text[],op text,arg jsonb,slot integer)
                ), locations as not materialized (
                    select l.id,l.parent_id,l.tag_no from asset.location l
                    where exists(select 1 from jsonb_to_recordset(?::jsonb)
                      as g(all_organizations boolean,org_ids jsonb)
                      where g.all_organizations or jsonb_exists(g.org_ids,l.effective_owner_org_id::text))
                ), positions(id) as (
                    select l.id from locations l join criteria f on l.id=f.root_location
                    union select l.id from locations l join positions p on l.parent_id=p.id
                ), classes as not materialized (
                    select c.id,c.parent_id from asset.equip_class c
                    where exists(select 1 from jsonb_to_recordset(?::jsonb)
                      as g(all_organizations boolean,all_specialties boolean,specialty_codes jsonb,all_domains boolean,domain_codes jsonb)
                      where g.all_organizations
                        and (g.all_specialties or jsonb_exists(g.specialty_codes,c.specialty_code))
                        and (g.all_domains or jsonb_exists(g.domain_codes,c.domain_code)))
                ), categories(id) as (
                    select c.id from classes c join criteria f on c.id=f.root_class
                    union select c.id from classes c join categories p on c.parent_id=p.id
                ), candidates as (
                    select e.id,e.equip_code,e.name,e.class_id,
                           case when f.custom then e.attr_version_id end as source_version,
                           case when f.custom then e.attrs end as source_attrs,
                           case when f.history then h.location_id else e.location_id end as location_id,
                           case when f.history then l.tag_no when e.location_id is not null then e.tag_no end as tag_no,
                           h.id as installation_id,h.installed_at,h.removed_at,h.created_at,
                           case when not f.history or (h.removed_at is null and e.location_id=h.location_id) then e.use_status end as use_status,
                           case when not f.history or (h.removed_at is null and e.location_id=h.location_id) then e.tech_status end as tech_status
                    from asset.equipment e cross join criteria f
                    left join asset.install_hist h on f.history and h.equipment_id=e.id
                    left join locations l on l.id=case when f.history then h.location_id else e.location_id end
                    where (f.equipment is null or e.id=f.equipment)
                      and (f.installation is null or h.id=f.installation)
                      and (not f.history or l.id is not null)
                      and (f.root_location is null or l.id in (select id from positions))
                      and (f.root_class is null or e.class_id in (select id from categories))
                      and (not f.custom or e.class_id=f.root_class)
                      and exists(select 1 from jsonb_to_recordset(?::jsonb)
                        as g(all_organizations boolean,org_ids jsonb,all_specialties boolean,specialty_codes jsonb,all_domains boolean,domain_codes jsonb)
                        where (g.all_organizations or jsonb_exists(g.org_ids,e.owner_org_id::text))
                          and (g.all_specialties or jsonb_exists(g.specialty_codes,e.specialty_code))
                          and (g.all_domains or jsonb_exists(g.domain_codes,e.domain_code)))
                ), searched as (
                    select c.* from candidates c cross join criteria f
                    where f.q='' or strpos(lower(c.equip_code),f.q)>0 or strpos(lower(c.name),f.q)>0 or strpos(lower(c.tag_no),f.q)>0
                ), matched as (
                    select c.id,c.equip_code,c.name,c.class_id,c.location_id,c.tag_no,c.installation_id,c.installed_at,
                           c.removed_at,c.created_at,c.use_status,c.tech_status,c.source_version,x.cells,x.sort_values
                    from searched c
                    cross join lateral (
                        select jsonb_object_agg(field,raw #>> '{}') filter(where op='column' and val is not null) as cells,
                               array_agg(val order by slot) filter(where slot>0) as sort_values,
                               bool_and(case
                                 when slot>0 or op='column' then true
                                 when val is null then false
                                 when op='eq' then val=arg when op='ne' then val<>arg
                                 when op='gt' or op='after' then val>arg when op='gte' then val>=arg
                                 when op='lt' or op='before' then val<arg when op='lte' then val<=arg
                                 when op='between' then val between (arg->0) and (arg->1)
                                 when op='is_false' then val='false'::jsonb when op='is_true' then val='true'::jsonb
                                 when op='contains' then strpos(raw #>> '{}',arg #>> '{}')>0
                                 when op='starts_with' then starts_with(raw #>> '{}',arg #>> '{}')
                                 when op='in' then arg @> val when op='not_in' then not (arg @> val)
                                 else false end) as accepted
                        from (
                            select p.*,raw,case
                              when kind='NUMBER' and jsonb_typeof(raw)='number' then raw
                              when kind='INTEGER' and jsonb_typeof(raw)='number' and txt ~ '^-?[0-9]+$' then raw
                              when kind='BOOLEAN' and jsonb_typeof(raw)='boolean' then raw
                              when jsonb_typeof(raw)='string' and txt<>'' then
                                case when kind in ('TEXT','TEXTAREA','DICT') then raw
                                  when kind='ENUM' and txt=any(choices) then raw
                                  when kind='DATE' and txt ~ '^[0-9]{4}-[0-9]{2}-[0-9]{2}$'
                                    and pg_input_is_valid(txt,'date') then raw
                                  when kind='DATETIME' and txt ~ '^[0-9]{4}-[0-9]{2}-[0-9]{2}[Tt].*(Z|z|[+-][0-9]{2}(:[0-9]{2}){0,2})$'
                                    and pg_input_is_valid(txt,'timestamptz')
                                    then to_jsonb(extract(epoch from regexp_replace(txt,'[.][0-9]+','')::timestamptz)
                                        +coalesce(substring(txt from '[.][0-9]+')::numeric,0)) end
                              end as val
                            from bindings p
                            cross join lateral (select case when c.source_version=any(p.versions)
                              then c.source_attrs #> p.path end as raw offset 0) r
                            cross join lateral (select raw #>> '{}' as txt) t
                            offset 0
                        ) typed
                    ) x
                    where x.accepted is not false
                ), ranks as (
                    select id,array_agg(place order by slot) as ordering from (
                        select m.id,p.slot,dense_rank() over(partition by p.slot order by
                          case when p.op='asc' then m.sort_values[p.slot] end asc nulls last,
                          case when p.op='desc' then m.sort_values[p.slot] end desc nulls last) as place
                        from bindings p cross join matched m where p.slot>0
                    ) ranked group by id
                )
                select n.total,w.* from (select count(*) as total from matched) n
                left join (select m.*,r.ordering from matched m left join ranks r using(id)
                    order by r.ordering,m.equip_code,m.id,m.installed_at desc,m.installation_id desc limit ? offset ?) w on true
                order by w.ordering,w.equip_code,w.id,w.installed_at desc,w.installation_id desc
                """,
                rs -> {
                    if (!rs.next()) throw denied();
                    long total = rs.getLong("total");
                    var rows = new ArrayList<Row>();
                    do {
                        if (rs.getObject("id") != null) rows.add(map(rs));
                    } while (rs.next());
                    return new PageResult<>(rows, total, page, size);
                },
                f.term(),
                f.locationId(),
                f.classId(),
                f.history(),
                f.equipmentId(),
                f.installationId(),
                parameters != null,
                parameters == null ? "[]" : parameters.bindings(),
                visible.locations() == null ? "[]" : visible.locations().json(),
                visible.classes() == null ? "[]" : visible.classes().json(),
                visible.equipment().json(),
                size,
                ((long) page - 1) * size);
    }

    private static Row map(ResultSet rs) throws SQLException {
        var entry =
                new EquipmentLedgerRef(
                        rs.getObject("id", UUID.class),
                        rs.getString("equip_code"),
                        rs.getString("name"),
                        rs.getString("tag_no"),
                        rs.getObject("location_id", UUID.class),
                        rs.getObject("installation_id", UUID.class),
                        rs.getObject("installed_at", OffsetDateTime.class),
                        rs.getObject("removed_at", OffsetDateTime.class),
                        rs.getString("use_status"),
                        rs.getString("tech_status"));
        return new Row(
                entry,
                rs.getObject("class_id", UUID.class),
                rs.getObject("created_at", OffsetDateTime.class),
                rs.getObject("source_version", UUID.class),
                EquipmentLedgerParameters.values(rs.getString("cells")),
                rs.getString("sort_values"));
    }

    private static BizException denied() {
        return new BizException(CommonErrors.ACCESS_DENIED);
    }

    private static BizException missing() {
        return new BizException(CommonErrors.NOT_FOUND);
    }
}
