package com.plant.eam.asset.app;

import com.plant.eam.asset.api.*;
import com.plant.eam.asset.domain.AssetErrors;
import com.plant.eam.asset.spi.EquipmentBusinessSourceProvider.*;
import com.plant.eam.audit.api.*;
import com.plant.eam.authz.api.*;
import com.plant.eam.common.*;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.*;
import com.plant.eam.org.api.OrgUnitVisibleReferenceApi;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.*;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** B01第3.2/4节、负责人Q-582：真实来源拆装及保管调拨，不复用首次建账或摘要EVENT。 */
@Service
@NoDataScope(reason = "Q-582：真实来源/设备父锁、原拟WRITE和目标位置READ；固定自有表SQL绑定，实际历史/位置/设备完整提交守卫")
public class EquipmentInstallationWriteService implements EquipmentInstallationWriteApi {
    private static final Set<String> FIELDS =
            Set.of(
                    "change_type",
                    "from_location_id",
                    "from_owner_org_id",
                    "status_before",
                    "to_location_id",
                    "to_owner_org_id",
                    "executedAt");
    private static final Set<String> TYPES = Set.of("INSTALL", "REMOVE", "TRANSFER", "SCRAP");
    // hardcode-ok: B01 equipment_event操作者姓名/来源类型/单号列容量。
    private static final int OPERATOR_LIMIT = 50, SOURCE_LIMIT = 40;
    private final EquipmentBusinessWriteCoordinator coordinator;
    private final JdbcTemplate jdbc;
    private final DataScopeChecker access;
    private final UserScopeApi scopes;
    private final OrgUnitVisibleReferenceApi organizations;
    private final AuditApi audit;
    private final Ids ids;
    private final Clock clock;
    private final ObjectMapper mapper;
    private final ApplicationEventPublisher events;

    public EquipmentInstallationWriteService(
            EquipmentBusinessWriteCoordinator coordinator,
            JdbcTemplate jdbc,
            DataScopeChecker access,
            UserScopeApi scopes,
            OrgUnitVisibleReferenceApi organizations,
            AuditApi audit,
            Ids ids,
            Clock clock,
            ObjectMapper mapper,
            ApplicationEventPublisher events) {
        this.coordinator = coordinator;
        this.jdbc = jdbc;
        this.access = access;
        this.scopes = scopes;
        this.organizations = organizations;
        this.audit = audit;
        this.ids = ids;
        this.clock = clock;
        this.mapper = mapper;
        this.events = events;
    }

    @Override
    @Transactional
    public InstallationResult execute(Request source) {
        if (source == null
                || (source.kind() != WriteKind.INSTALLATION && source.kind() != WriteKind.SCRAP)
                || source.payload() == null
                || !source.payload().isObject()
                || !source.payload().propertyNames().equals(FIELDS)
                || !TYPES.contains(source.payload().path("change_type").asText())) throw bad();
        if ((source.kind() == WriteKind.SCRAP)
                != "SCRAP".equals(source.payload().path("change_type").asText())) throw bad();
        var outcome = coordinator.executeAuthorized(source, receipt -> write(source, receipt));
        var result = outcome.result();
        if (!source.equipmentId().toString().equals(result.path("equipmentId").asText())
                || !result.path("version").isIntegralNumber()
                || result.path("version").asInt(-1) < 0)
            throw new BizException(CommonErrors.INTERNAL_ERROR);
        return new InstallationResult(
                source.equipmentId(), result.path("version").asInt(), outcome.replayed());
    }

    private JsonNode write(Request request, EquipmentBusinessSourceGuard.Receipt receipt) {
        var authorization = receipt.authorization();
        // hardcode-ok: B01 equipment_event操作者/来源类型与单号的既有列容量。
        if (authorization.operatorName().length() > OPERATOR_LIMIT
                || request.docType().length() > SOURCE_LIMIT
                || (authorization.docNo() != null && authorization.docNo().length() > SOURCE_LIMIT))
            throw denied();
        var p = request.payload();
        UUID id = request.equipmentId(), actor = authorization.actorId();
        String type = p.path("change_type").asText();
        OffsetDateTime at;
        try {
            at = OffsetDateTime.parse(p.path("executedAt").asText()).truncatedTo(ChronoUnit.MICROS);
        } catch (java.time.format.DateTimeParseException failure) {
            throw bad();
        }
        if (at.toInstant().isAfter(clock.instant())) throw invalid();
        var before = rows("select to_jsonb(e) from asset.equipment e where id=?", id).getFirst();
        UUID old = uuid(before, "location_id"),
                target = uuid(p, "to_location_id"),
                requestedOwner = uuid(p, "to_owner_org_id");
        if (!Objects.equals(old, uuid(p, "from_location_id"))
                || !Objects.equals(uuid(before, "owner_org_id"), uuid(p, "from_owner_org_id"))
                || !before.path("use_status").equals(p.path("status_before"))
                || ("SCRAP".equals(type)
                        ? !"PENDING_SCRAP".equals(before.path("use_status").asText())
                        : Set.of("PENDING_SCRAP", "SCRAPPED")
                                .contains(before.path("use_status").asText()))) throw invalid();
        if (("SCRAP".equals(type) && (target != null || requestedOwner != null))
                || ("INSTALL".equals(type) && (old != null || target == null))
                || ("REMOVE".equals(type) && (old == null || target != null))
                || ("TRANSFER".equals(type)
                        && target == null
                        && (old != null || requestedOwner == null))) throw invalid();

        // 规格：Q-582；父行已由协调器锁定，位置按UUID固定顺序锁定以串行占用和位置属地维护。
        var positions = new TreeSet<UUID>();
        if (old != null) positions.add(old);
        if (target != null) positions.add(target);
        var frozenPositions = new LinkedHashMap<UUID, List<JsonNode>>();
        for (UUID position : positions) {
            if (position.equals(target)) access.requireRead("ASSET_LOCATION", position);
            var locked =
                    rows(
                            "select to_jsonb(l) from asset.location l where id=? for update",
                            position);
            if (locked.size() != 1) throw new BizException(CommonErrors.NOT_FOUND);
            frozenPositions.put(position, locked);
        }
        JsonNode position = target == null ? null : frozenPositions.get(target).getFirst();
        if (position != null
                && (!"ACTIVE".equals(position.path("status").asText())
                        || !Set.of("TAG", "SUB_TAG").contains(position.path("node_type").asText())
                        || !position.hasNonNull("tag_no"))) throw invalid();
        UUID owner =
                position == null
                        ? (requestedOwner == null ? uuid(before, "owner_org_id") : requestedOwner)
                        : uuid(position, "effective_owner_org_id");
        UUID unit = position == null ? null : uuid(position, "unit_id");
        String tag =
                "SCRAP".equals(type) && before.hasNonNull("tag_no")
                        ? before.path("tag_no").asText()
                        : (position == null ? null : position.path("tag_no").asText());
        if (target == null
                && requestedOwner != null
                && !requestedOwner.equals(organizations.lockActiveVisible(requestedOwner)))
            throw denied();
        requireScope(actor, id, before, uuid(before, "owner_org_id"));
        requireScope(actor, id, before, owner);

        var histories =
                rows(
                        """
                        select to_jsonb(h) from asset.install_hist h where equipment_id=? order by id for update
                        """,
                        id);
        var open = histories.stream().filter(h -> !h.hasNonNull("removed_at")).toList();
        if (old == null
                ? !open.isEmpty()
                : open.size() != 1 || !old.equals(uuid(open.getFirst(), "location_id")))
            throw invalid();
        validateIntervals(histories);
        // 规格：Q-584。报废时刻之后不得仍有安装占用，闭合的未来历史也不能忽略。
        if ("SCRAP".equals(type))
            for (var history : histories)
                if (!open.contains(history)
                        && history.hasNonNull("removed_at")
                        && time(history, "removed_at").toInstant().isAfter(at.toInstant()))
                    throw invalid();
        if (old != null
                && at.toInstant().isBefore(time(open.getFirst(), "installed_at").toInstant()))
            throw invalid();
        // 新安装占用[at,+infinity)，未来/闭合历史亦参与冲突判断。
        if (target != null) {
            for (var h : histories)
                if (!open.contains(h)
                        && (!h.hasNonNull("removed_at")
                                || time(h, "removed_at").toInstant().isAfter(at.toInstant())))
                    throw invalid();
            requireFree(target, id, at);
        }
        var stamp =
                mapper.createObjectNode()
                        .put("docType", request.docType())
                        .put("docId", request.docId().toString())
                        .put("actionInstanceId", request.actionInstanceId().toString());
        var now = OffsetDateTime.now(clock).truncatedTo(ChronoUnit.MICROS);
        if (old != null) {
            int updated =
                    jdbc.update(
                            """
                            update asset.install_hist set removed_at=?,remove_source=cast(? as jsonb) where id=? and removed_at is null
                            """,
                            at,
                            stamp.toString(),
                            uuid(open.getFirst(), "id"));
            if (updated != 1) throw conflict();
            record(request, authorization, "REMOVE", old, at, now);
        }
        if (target != null) {
            jdbc.update(
                    """
                    insert into asset.install_hist(id,equipment_id,location_id,installed_at,install_source,created_at)
                    values(?,?,?,?,cast(? as jsonb),?)
                    """,
                    ids.newId(),
                    id,
                    target,
                    at,
                    stamp.toString(),
                    now);
            record(request, authorization, "INSTALL", target, at, now);
        }
        if ("TRANSFER".equals(type)) record(request, authorization, "TRANSFER", target, at, now);
        if ("SCRAP".equals(type)) {
            record(request, authorization, "SCRAP", old, at, now);
            record(request, authorization, "USE_STATUS", old, at, now);
        }
        int next = Math.addExact(before.path("version").asInt(), 1);
        int updated =
                jdbc.update(
                        """
                        update asset.equipment set
                            location_id=?,tag_no=?,owner_org_id=?,unit_id=?,use_status=?,updated_at=?,updated_by=?,version=version+1
                        where id=? and version=?
                        """,
                        target,
                        tag,
                        owner,
                        unit,
                        "SCRAP".equals(type) ? "SCRAPPED" : before.path("use_status").asText(),
                        now,
                        actor,
                        id,
                        before.path("version").asInt());
        if (updated != 1) throw conflict();
        var frozen = snapshot(id);
        Runnable verify =
                () -> {
                    receipt.verify();
                    requireScope(actor, id, before, uuid(before, "owner_org_id"));
                    requireScope(actor, id, before, owner);
                    if (!frozen.equals(snapshot(id))) throw conflict();
                    for (var entry : frozenPositions.entrySet())
                        if (!entry.getValue()
                                .equals(
                                        rows(
                                                """
                                                select to_jsonb(l) from asset.location l where id=?
                                                """,
                                                entry.getKey()))) throw conflict();
                    if (target != null) {
                        access.requireRead("ASSET_LOCATION", target);
                        requireFree(target, id, at);
                    }
                    if (target == null
                            && requestedOwner != null
                            && !requestedOwner.equals(
                                    organizations.lockActiveVisible(requestedOwner)))
                        throw denied();
                };
        verify.run();
        if (audit.log(
                        new AuditCommand(
                                "BUSINESS",
                                "asset.equipment.business-installation",
                                "asset",
                                "EQUIPMENT",
                                id,
                                actor,
                                authorization.operatorName(),
                                "执行设备拆装或调拨",
                                Map.of(
                                        "before",
                                        before,
                                        "after",
                                        frozen.getFirst(),
                                        "sourceDocType",
                                        request.docType(),
                                        "sourceDocId",
                                        request.docId(),
                                        "actionInstanceId",
                                        request.actionInstanceId(),
                                        "executedAt",
                                        at)))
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
        events.publishEvent(new EquipmentSearchIndexer.Changed(id));
        if (old != null) events.publishEvent(new EquipmentRemoved(id, old, at));
        if (target != null) events.publishEvent(new EquipmentInstalled(id, target, at));
        if ("SCRAP".equals(type))
            events.publishEvent(new EquipmentUseStatusChanged(id, "PENDING_SCRAP", "SCRAPPED", at));
        verify.run();
        return mapper.createObjectNode().put("equipmentId", id.toString()).put("version", next);
    }

    private void requireScope(UUID actor, UUID id, JsonNode equipment, UUID owner) {
        var filter = scopes.scopeOf(actor, "EQUIPMENT", true);
        if (filter == null
                || !actor.equals(filter.userId())
                || !"EQUIPMENT".equals(filter.docType())) throw denied();
        var proposed =
                new DocumentScope(
                        owner == null ? Set.of() : Set.of(owner),
                        equipment.path("specialty_code").asText(),
                        equipment.path("domain_code").asText(),
                        true,
                        true,
                        true);
        if (!filter.includesDocument(id, proposed, true))
            throw new BizException(CommonErrors.NOT_FOUND);
    }

    private void requireFree(UUID target, UUID id, OffsetDateTime at) {
        Boolean occupied =
                jdbc.queryForObject(
                        """
                        select exists(select 1 from asset.equipment where location_id=? and id<>?)
                            or exists(select 1 from asset.install_hist where location_id=? and equipment_id<>?
                                and (removed_at is null or removed_at>?) and (removed_at is null or installed_at<removed_at))
                        """,
                        Boolean.class,
                        target,
                        id,
                        target,
                        id,
                        at);
        if (Boolean.TRUE.equals(occupied)) throw invalid();
    }

    private void validateIntervals(List<JsonNode> histories) {
        for (int i = 0; i < histories.size(); i++) {
            var a = histories.get(i);
            var start = time(a, "installed_at").toInstant();
            var end = a.hasNonNull("removed_at") ? time(a, "removed_at").toInstant() : Instant.MAX;
            if (end.isBefore(start)) throw invalid();
            for (int j = 0; j < i; j++) {
                var b = histories.get(j);
                var bs = time(b, "installed_at").toInstant();
                var be =
                        b.hasNonNull("removed_at")
                                ? time(b, "removed_at").toInstant()
                                : Instant.MAX;
                if (start.isBefore(end)
                        && bs.isBefore(be)
                        && start.isBefore(be)
                        && bs.isBefore(end)) throw invalid();
            }
        }
    }

    private void record(
            Request request,
            Authorization source,
            String type,
            UUID location,
            OffsetDateTime at,
            OffsetDateTime now) {
        jdbc.update(
                """
                insert into asset.equipment_event(id,created_at,created_by,equipment_id,location_id,event_type,occurred_at,title,
                    source_doc_type,source_doc_id,source_doc_no,operator_id,operator_name,attrs)
                values(?,?,?,?,?,?,?,?,?,?,?,?,?,cast(? as jsonb))
                """,
                ids.newId(),
                now,
                source.actorId(),
                request.equipmentId(),
                location,
                type,
                at,
                "执行设备变动申请：" + source.docNo(),
                request.docType(),
                request.docId(),
                source.docNo(),
                source.actorId(),
                source.operatorName(),
                "USE_STATUS".equals(type)
                        ? mapper.createObjectNode()
                                .put("oldStatus", "PENDING_SCRAP")
                                .put("newStatus", "SCRAPPED")
                                .toString()
                        : null);
    }

    private List<List<JsonNode>> snapshot(UUID id) {
        return List.of(
                rows("select to_jsonb(e) from asset.equipment e where id=?", id),
                rows(
                        """
                        select to_jsonb(h) from asset.install_hist h where equipment_id=? order by id
                        """,
                        id),
                rows(
                        """
                        select to_jsonb(e) from asset.equipment_event e where equipment_id=? order by id
                        """,
                        id),
                rows(
                        """
                        select to_jsonb(s) from asset.equipment_sub_row s where equipment_id=? order by id
                        """,
                        id));
    }

    private List<JsonNode> rows(String sql, UUID id) {
        // sql-ok: Q-582仅本类固定SQL，所有编号绑定；无客户端SQL片段。
        return jdbc.query(sql, (rs, n) -> mapper.readTree(rs.getString(1)), id);
    }

    private UUID uuid(JsonNode node, String field) {
        return node.hasNonNull(field) ? UUID.fromString(node.path(field).asText()) : null;
    }

    private OffsetDateTime time(JsonNode node, String field) {
        return OffsetDateTime.parse(node.path(field).asText());
    }

    private BizException invalid() {
        return new BizException(AssetErrors.EQUIPMENT_CHANGE_ACTION_INVALID);
    }

    private BizException bad() {
        return new BizException(CommonErrors.BAD_REQUEST);
    }

    private BizException denied() {
        return new BizException(CommonErrors.ACCESS_DENIED);
    }

    private BizException conflict() {
        return new BizException(CommonErrors.VERSION_CONFLICT);
    }
}
