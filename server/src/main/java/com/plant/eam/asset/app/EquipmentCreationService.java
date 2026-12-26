package com.plant.eam.asset.app;

import com.plant.eam.asset.api.*;
import com.plant.eam.asset.domain.AssetErrors;
import com.plant.eam.audit.api.*;
import com.plant.eam.common.*;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.*;
import com.plant.eam.config.api.NumberingApi;
import com.plant.eam.file.api.FileBusinessReferenceApi;
import com.plant.eam.org.api.OrgUnitVisibleReferenceApi;
import java.sql.SQLException;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.*;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Q-537/544：首次建账初始化；后续拆装和审批状态不经此入口。 */
@Service
@NoDataScope(
        reason =
                "Q-536/537/544：插入前拟属地WRITE/分类READ及主数据守卫；位置READ/锁定真实占用，插入后父WRITE/version及参数/文件/审计同事务前后复核")
public class EquipmentCreationService {
    // hardcode-ok: Q-537批准的首次建账状态，后三种必须通过设备变动审批。
    private static final Set<String> INITIAL_USE =
            Set.of("RUNNING", "STANDBY", "UNDER_REPAIR", "OUTSOURCED", "IDLE");
    private final EquipmentMasterReviews reviews;
    private final JdbcTemplate jdbc;
    private final EquipmentStatusWriteGuard guard;
    private final EquipmentMasterReferenceService references;
    private final EquipmentValuesService values;
    private final EquipmentMetadataValidator metadata;
    private final LocationApi locations;
    private final OrgUnitVisibleReferenceApi organizations;
    private final FileBusinessReferenceApi files;
    private final NumberingApi numbers;
    private final AuditApi audit;
    private final Ids ids;
    private final Clock clock;
    private final ObjectMapper mapper;
    private final ApplicationEventPublisher events;

    public EquipmentCreationService(
            EquipmentMasterReviews reviews,
            JdbcTemplate jdbc,
            EquipmentStatusWriteGuard guard,
            EquipmentMasterReferenceService references,
            EquipmentValuesService values,
            EquipmentMetadataValidator metadata,
            LocationApi locations,
            OrgUnitVisibleReferenceApi organizations,
            FileBusinessReferenceApi files,
            NumberingApi numbers,
            AuditApi audit,
            Ids ids,
            Clock clock,
            ObjectMapper mapper,
            ApplicationEventPublisher events) {
        this.reviews = reviews;
        this.jdbc = jdbc;
        this.guard = guard;
        this.references = references;
        this.values = values;
        this.metadata = metadata;
        this.locations = locations;
        this.organizations = organizations;
        this.files = files;
        this.numbers = numbers;
        this.audit = audit;
        this.ids = ids;
        this.clock = clock;
        this.mapper = mapper;
        this.events = events;
    }

    @Transactional
    public EquipmentCreatedRef create(EquipmentCreateRequest request) {
        return process(request, "SINGLE", null);
    }

    @Transactional
    public UUID submitCreate(EquipmentCreateRequest request) {
        var lines = new java.util.ArrayList<EquipmentMasterReviews.Line>();
        process(request, "SINGLE", lines);
        return reviews.submit(lines);
    }

    EquipmentCreatedRef process(
            EquipmentCreateRequest request,
            String origin,
            java.util.List<EquipmentMasterReviews.Line> preview) {
        if (request == null
                || request.getName() == null
                || request.getName().isBlank()
                || request.getClassId() == null
                || request.getManufacturerId() == null
                || request.getModelId() == null
                || request.getUseStatus() == null
                || !INITIAL_USE.contains(request.getUseStatus())
                || request.getTechStatus() == null
                || !Set.of("GOOD", "DEFECTIVE", "BAD").contains(request.getTechStatus())
                || request.getSpecialEquipment() == null
                || request.getAttrs() == null
                || !request.getAttrs().isObject()
                || request.getAttrVersionId() == null
                || (request.getLocationId() == null) == (request.getCustodianOrgId() == null))
            throw bad();
        var principal = principal();
        UUID actor = principal.userId(), id = ids.newId();
        JsonNode position =
                request.getLocationId() == null ? null : lockPosition(request.getLocationId());
        UUID owner =
                position == null
                        ? request.getCustodianOrgId()
                        : uuid(position, "effective_owner_org_id");
        if (owner == null) throw new BizException(AssetErrors.LOCATION_ACTION_INVALID);
        if (position == null && !owner.equals(organizations.lockActiveVisible(owner)))
            throw denied();
        var selected =
                references.lockForCreate(
                        id,
                        owner,
                        request.getClassId(),
                        request.getManufacturerId(),
                        request.getModelId());
        UUID unit = position == null ? null : uuid(position, "unit_id");
        String tag = position == null ? null : text(position, "tag_no");
        UUID location = request.getLocationId();
        if (location != null) requireFree(location, null);
        var metadataNode = mapper.createObjectNode();
        metadataNode.put("special_equipment", request.getSpecialEquipment());
        metadataNode.put("se_kind_code", request.getSeKindCode());
        metadataNode.put("se_catalog_code", request.getSeCatalogCode());
        metadataNode.put("asset_category_code", request.getAssetCategoryCode());
        var empty = mapper.createObjectNode();
        empty.put("special_equipment", false);
        metadata.validate(empty, metadataNode);
        if (!actor.equals(
                guard.authorizeCreation(
                        id,
                        owner,
                        selected.classification().specialtyCode(),
                        selected.classification().domainCode()))) throw denied();
        values.validateCreation(
                actor,
                id,
                owner,
                selected.classification().specialtyCode(),
                selected.classification().domainCode(),
                request.getClassId(),
                request.getAttrVersionId(),
                request.getAttrs());
        var line =
                reviews.creation(
                        origin,
                        owner,
                        selected.classification().specialtyCode(),
                        selected.classification().domainCode(),
                        request);
        if (preview != null) {
            preview.add(line);
            return null;
        }
        reviews.verify(line, true);
        String code = numbers.next("ASSET_EQUIP_CODE", Map.of());
        if (code == null || !code.matches("EQ[0-9]{7}"))
            throw new BizException(CommonErrors.INTERNAL_ERROR);
        if (!actor.equals(
                guard.authorizeCreation(
                        id,
                        owner,
                        selected.classification().specialtyCode(),
                        selected.classification().domainCode()))) throw denied();
        var at = OffsetDateTime.now(clock).truncatedTo(ChronoUnit.MICROS);
        // 规格：Q-543。关键性由后续真实评估产生；特种值按请求保存，真实位号不套用分类提示前缀。
        try {
            jdbc.update(
                    """
                insert into asset.equipment(id,created_at,created_by,equip_code,name,class_id,specialty_code,domain_code,
                    location_id,tag_no,owner_org_id,unit_id,manufacturer_id,model_id,serial_no,manufacture_date,
                    commission_date,use_status,tech_status,special_equipment,se_kind_code,se_catalog_code,
                    asset_category_code,fin_asset_no,design_tag_no,dynamic_seal_count,static_seal_count,remark)
                values(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                """,
                    id,
                    at,
                    actor,
                    code,
                    request.getName(),
                    request.getClassId(),
                    selected.classification().specialtyCode(),
                    selected.classification().domainCode(),
                    location,
                    tag,
                    owner,
                    unit,
                    request.getManufacturerId(),
                    request.getModelId(),
                    request.getSerialNo(),
                    request.getManufactureDate(),
                    request.getCommissionDate(),
                    request.getUseStatus(),
                    request.getTechStatus(),
                    request.getSpecialEquipment(),
                    request.getSeKindCode(),
                    request.getSeCatalogCode(),
                    request.getAssetCategoryCode(),
                    request.getFinAssetNo(),
                    request.getDesignTagNo(),
                    request.getDynamicSealCount(),
                    request.getStaticSealCount(),
                    request.getRemark());
        } catch (DataIntegrityViolationException failure) {
            for (Throwable cause = failure; cause != null; cause = cause.getCause())
                if (cause instanceof SQLException sql && "23505".equals(sql.getSQLState()))
                    throw new BizException(AssetErrors.EQUIPMENT_CREATION_CONFLICT);
            throw failure;
        }
        // 新父在核拟归属后插入，参数/版本尚为空：服务器捕获的历史证明必为空，不能把请求当旧值保留。
        var parameters =
                values.prepareFieldChange(
                        id,
                        0,
                        request.getClassId(),
                        request.getAttrVersionId(),
                        request.getAttrs());
        var validated = parameters.result();
        jdbc.update(
                "update asset.equipment set attrs=cast(? as jsonb),attr_version_id=? where id=? and version=0",
                validated.values().toString(),
                validated.templateVersionId(),
                id);
        if (location != null) {
            jdbc.update(
                    "insert into asset.install_hist(id,equipment_id,location_id,installed_at,created_at) values(?,?,?,?,?)",
                    ids.newId(),
                    id,
                    location,
                    at,
                    at);
            jdbc.update(
                    """
                insert into asset.equipment_event(id,created_at,created_by,equipment_id,location_id,event_type,
                    occurred_at,title,operator_id,operator_name)
                values(?,?,?,?,?,'INSTALL',?,'首次建账安装',?,?)
                """,
                    ids.newId(),
                    at,
                    actor,
                    id,
                    location,
                    at,
                    actor,
                    principal.getUsername());
        }
        var fileIds = new TreeSet<UUID>();
        validated
                .referenceValues()
                .getOrDefault("FILE", Map.of())
                .values()
                .forEach(
                        array ->
                                array.forEach(file -> fileIds.add(UUID.fromString(file.asText()))));
        for (UUID file : fileIds)
            if (!file.equals(files.bind(file, "EQUIPMENT", id))) throw denied();
        var frozen = snapshot(id);
        Runnable verify =
                () -> {
                    if (!actor.equals(guard.lockForEdit(id, 0).actorId())
                            || !frozen.equals(snapshot(id))) throw changed();
                    if (position == null) {
                        if (!owner.equals(organizations.lockActiveVisible(owner))) throw denied();
                    } else {
                        if (!position.equals(lockPosition(location))) throw changed();
                        requireFree(location, id);
                    }
                    metadata.validate(empty, metadataNode);
                    parameters.verify(0);
                    if (!frozen.equals(snapshot(id))) throw changed();
                };
        verify.run();
        if (audit.log(
                        new AuditCommand(
                                "BUSINESS",
                                "asset.equipment.create",
                                "asset",
                                "EQUIPMENT",
                                id,
                                actor,
                                principal.getUsername(),
                                "首次建立设备台账",
                                Map.of("after", frozen)))
                == null) throw new BizException(CommonErrors.INTERNAL_ERROR);
        verify.run();
        TransactionSynchronizationManager.registerSynchronization(
                new TransactionSynchronization() {
                    @Override
                    public void beforeCommit(boolean readOnly) {
                        if (readOnly) throw denied();
                        verify.run();
                    }
                });
        // 规格：B01第7节/Q-545。仍在原事务内发布，提交前回执拒绝时事务监听者不得收到。
        events.publishEvent(new EquipmentSearchIndexer.Changed(id));
        events.publishEvent(new EquipmentCreated(id, request.getClassId(), at));
        if (location != null) events.publishEvent(new EquipmentInstalled(id, location, at));
        return new EquipmentCreatedRef(id, code, 0);
    }

    private JsonNode lockPosition(UUID location) {
        var before = locations.get(location);
        var rows =
                jdbc.query(
                        "select to_jsonb(l) from asset.location l where id=? for update",
                        (rs, n) -> mapper.readTree(rs.getString(1)),
                        location);
        var after = locations.get(location);
        if (rows.size() != 1
                || before == null
                || after == null
                || !location.equals(after.id())
                || before.version() != after.version()
                || !before.equals(after)) throw changed();
        var row = rows.getFirst();
        if (!"ACTIVE".equals(text(row, "status"))
                || !Set.of("TAG", "SUB_TAG").contains(text(row, "node_type"))
                || text(row, "tag_no") == null)
            throw new BizException(AssetErrors.LOCATION_ACTION_INVALID);
        return row;
    }

    private void requireFree(UUID location, UUID self) {
        Boolean occupied =
                jdbc.queryForObject(
                        """
            select exists(select 1 from asset.equipment where location_id=? and (?::uuid is null or id<>?))
                or exists(select 1 from asset.install_hist where location_id=? and removed_at is null
                    and (?::uuid is null or equipment_id<>?))
            """,
                        Boolean.class,
                        location,
                        self,
                        self,
                        location,
                        self,
                        self);
        if (!Boolean.FALSE.equals(occupied))
            throw new BizException(AssetErrors.LOCATION_ACTION_INVALID);
    }

    private List<List<JsonNode>> snapshot(UUID id) {
        return List.of(
                rows("select to_jsonb(e) from asset.equipment e where id=?", id),
                rows(
                        "select to_jsonb(h) from asset.install_hist h where equipment_id=? order by id",
                        id),
                rows(
                        "select to_jsonb(e) from asset.equipment_event e where equipment_id=? order by id",
                        id),
                rows(
                        "select to_jsonb(r) from asset.equipment_sub_revision r where equipment_id=? order by id",
                        id),
                rows(
                        "select to_jsonb(r) from asset.equipment_sub_row r where equipment_id=? order by id",
                        id));
    }

    private List<JsonNode> rows(String sql, UUID id) {
        return jdbc.query(sql, (rs, n) -> mapper.readTree(rs.getString(1)), id);
    }

    private static String text(JsonNode n, String key) {
        return n.path(key).isNull() ? null : n.path(key).asText();
    }

    private static UUID uuid(JsonNode n, String key) {
        String value = text(n, key);
        return value == null ? null : UUID.fromString(value);
    }

    private static UserPrincipal principal() {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null
                || !auth.isAuthenticated()
                || !(auth.getPrincipal() instanceof UserPrincipal p)
                || p.userId() == null) throw new BizException(CommonErrors.AUTHENTICATION_REQUIRED);
        return p;
    }

    private static BizException bad() {
        return new BizException(CommonErrors.BAD_REQUEST);
    }

    private static BizException denied() {
        return new BizException(CommonErrors.ACCESS_DENIED);
    }

    private static BizException changed() {
        return new BizException(CommonErrors.VERSION_CONFLICT);
    }
}
