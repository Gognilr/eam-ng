package com.plant.eam.asset.app;

import com.plant.eam.asset.domain.AssetErrors;
import com.plant.eam.asset.spi.EquipmentBusinessSourceProvider;
import com.plant.eam.authz.api.DataScopeChecker;
import com.plant.eam.authz.api.PermissionApi;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.Ids;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.NoDataScope;
import com.plant.eam.common.security.UserPrincipal;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Q-580/581/582：设备变动拥有方的真实在线状态/拆装执行来源；无后台事件证明时不授权。 */
@Service
@Transactional(propagation = Propagation.MANDATORY)
@NoDataScope(reason = "Q-580：真实申请固定id/execute/申请WRITE及设备WRITE；父行锁、动作证明与原业务快照持续复核")
public class EquipmentChangeSourceService implements EquipmentBusinessSourceProvider {
    // hardcode-ok: Q-581负责人确认的既定普通使用状态骨架。
    private static final Set<String> ORDINARY =
            Set.of("RUNNING", "STANDBY", "UNDER_REPAIR", "OUTSOURCED", "IDLE");
    private final EquipmentScrapSource scraps;
    private final JdbcTemplate jdbc;
    private final PermissionApi permissions;
    private final DataScopeChecker access;
    private final Ids ids;
    private final Clock clock;
    private final ObjectMapper mapper;

    public EquipmentChangeSourceService(
            EquipmentScrapSource scraps,
            JdbcTemplate jdbc,
            PermissionApi permissions,
            DataScopeChecker access,
            Ids ids,
            Clock clock,
            ObjectMapper mapper) {
        this.scraps = scraps;
        this.jdbc = jdbc;
        this.permissions = permissions;
        this.access = access;
        this.ids = ids;
        this.clock = clock;
        this.mapper = mapper;
    }

    @Override
    public String docType() {
        return "EQUIP_CHANGE";
    }

    /** 仅由本模块执行命令调用；所有事实均重新取真实申请，动作ID不由客户端提供。 */
    public Request prepare(UUID changeId, OffsetDateTime executedAt) {
        var actor = principal();
        authorize(changeId, actor.userId());
        var changes =
                jdbc.query(
                        "select to_jsonb(c) from asset.equipment_change c where id=? for update",
                        (rs, n) -> mapper.readTree(rs.getString(1)),
                        changeId);
        if (changes.size() != 1) throw new BizException(CommonErrors.NOT_FOUND);
        var change = changes.getFirst();
        if (!"APPROVED".equals(change.path("status").asText()) || executedAt == null)
            throw invalid();
        UUID equipment = UUID.fromString(change.path("equipment_id").asText());
        access.requireWrite("EQUIPMENT", equipment);
        boolean installation = installation(change);
        // Q-577：执行记载实际发生时刻；未来时刻只能属于计划，不能先改变设备状态。
        if (executedAt.toInstant().isAfter(clock.instant())) throw invalid();
        if (installation) {
            // Q-582：先核完整输入时刻，再统一PG微秒精度，避免列与来源载荷不一致。
            executedAt = executedAt.truncatedTo(java.time.temporal.ChronoUnit.MICROS);
        }
        String target = installation ? null : target(change);
        var states =
                jdbc.queryForList(
                        "select use_status from asset.equipment where id=? for update",
                        String.class,
                        equipment);
        if (states.size() != 1) throw new BizException(CommonErrors.NOT_FOUND);
        if (!installation
                && !states.getFirst().equals(target)
                && !states.getFirst().equals(change.path("status_before").asText()))
            throw invalid();
        var payload =
                installation
                        ? installationPayload(change, executedAt)
                        : mapper.createObjectNode()
                                .put("status", target)
                                .put("reason", reason(change));
        UUID actionId = ids.newId();
        jdbc.update(
                """
                insert into asset.equipment_change_action(id,created_at,created_by,change_id,equipment_id,
                    source_version,action_code,executed_at,operator_name,payload,source_snapshot)
                select ?,?,?,c.id,c.equipment_id,c.version,'EXECUTE',?,?,cast(? as jsonb),
                    to_jsonb(c)-ARRAY['status','version','updated_at','updated_by','executed_at']::text[]
                from asset.equipment_change c where c.id=? and c.status='APPROVED'
                """,
                actionId,
                OffsetDateTime.now(clock),
                actor.userId(),
                executedAt,
                actor.getUsername(),
                payload.toString(),
                changeId);
        var request =
                new Request(
                        docType(),
                        changeId,
                        actionId,
                        equipment,
                        installation ? WriteKind.INSTALLATION : WriteKind.USE_STATUS,
                        payload);
        verify(request);
        var frozen = actionRows(actionId);
        TransactionSynchronizationManager.registerSynchronization(
                new TransactionSynchronization() {
                    @Override
                    public void beforeCommit(boolean readOnly) {
                        if (readOnly || !frozen.equals(actionRows(actionId)))
                            throw new BizException(CommonErrors.VERSION_CONFLICT);
                        verify(request);
                    }
                });
        return request;
    }

    private List<JsonNode> actionRows(UUID id) {
        return jdbc.query(
                "select to_jsonb(a) from asset.equipment_change_action a where id=?",
                (rs, n) -> mapper.readTree(rs.getString(1)),
                id);
    }

    @Override
    public Authorization verify(Request request) {
        if (request != null) {
            var authorization = scraps.authorization(request);
            if (authorization.isPresent()) return authorization.get();
        }
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        var actor = principal();
        if (request == null
                || !docType().equals(request.docType())
                || request.kind() == null
                || !Set.of(WriteKind.USE_STATUS, WriteKind.INSTALLATION).contains(request.kind()))
            throw denied();
        authorize(request.docId(), actor.userId());
        var records =
                jdbc.query(
                        """
                        select to_jsonb(a) as proof,to_jsonb(c) as application,
                            a.source_snapshot=(to_jsonb(c)-ARRAY['status','version','updated_at','updated_by','executed_at']::text[]) as same_source,
                            ((c.status='APPROVED' and c.version=a.source_version and c.executed_at is null)
                            or (c.status='DONE' and c.version=a.source_version+1 and c.executed_at=a.executed_at and c.updated_by=a.created_by)) as valid_phase
                        from asset.equipment_change_action a join asset.equipment_change c on c.id=a.change_id
                        where a.id=? and a.change_id=? and a.equipment_id=? and c.equipment_id=a.equipment_id
                        """,
                        (rs, n) ->
                                new Proof(
                                        mapper.readTree(rs.getString("proof")),
                                        mapper.readTree(rs.getString("application")),
                                        rs.getBoolean("same_source"),
                                        rs.getBoolean("valid_phase")),
                        request.actionInstanceId(),
                        request.docId(),
                        request.equipmentId());
        if (records.size() != 1) throw denied();
        var proof = records.getFirst();
        var action = proof.action();
        if (!actor.userId().toString().equals(action.path("created_by").asText())
                || !actor.getUsername().equals(action.path("operator_name").asText())
                || !"EXECUTE".equals(action.path("action_code").asText())
                || !proof.sameSource()
                || !proof.validPhase()) throw denied();
        if (!action.path("payload").equals(request.payload()))
            throw new BizException(CommonErrors.VERSION_CONFLICT);
        if (installation(proof.application())) {
            if (request.kind() != WriteKind.INSTALLATION
                    || !installationPayload(
                                    proof.application(),
                                    OffsetDateTime.parse(action.path("executed_at").asText()))
                            .equals(request.payload())) throw denied();
        } else {
            String target = target(proof.application());
            if (request.kind() != WriteKind.USE_STATUS
                    || !target.equals(request.payload().path("status").asText())
                    || !reason(proof.application())
                            .equals(request.payload().path("reason").asText())) throw denied();
        }
        access.requireWrite("EQUIPMENT", request.equipmentId());
        if (SecurityContextHolder.getContext().getAuthentication() != authentication)
            throw denied();
        return new Authorization(
                request,
                actor.userId(),
                actor.getUsername(),
                proof.application().path("doc_no").asText(),
                null);
    }

    private String target(JsonNode change) {
        String before = change.path("status_before").asText();
        if ("SEAL".equals(change.path("change_type").asText())) {
            if (!ORDINARY.contains(before) && !"SEALED".equals(before)) throw invalid();
            return "SEALED";
        }
        String after = change.path("status_after").asText();
        if (!"UNSEAL".equals(change.path("change_type").asText())
                || !"SEALED".equals(before)
                || !ORDINARY.contains(after)) throw invalid();
        return after;
    }

    private boolean installation(JsonNode change) {
        return Set.of("INSTALL", "REMOVE", "TRANSFER")
                .contains(change.path("change_type").asText());
    }

    private JsonNode installationPayload(JsonNode change, OffsetDateTime at) {
        var result = mapper.createObjectNode();
        for (String field :
                List.of(
                        "change_type",
                        "from_location_id",
                        "from_owner_org_id",
                        "status_before",
                        "to_location_id",
                        "to_owner_org_id")) result.set(field, change.get(field));
        result.put(
                "executedAt",
                at.toInstant().truncatedTo(java.time.temporal.ChronoUnit.MICROS).toString());
        return result;
    }

    /** 状态履历使用真实单号摘要；审批长原因完整保留在申请及冻结快照，不截断。 */
    private String reason(JsonNode change) {
        return "执行设备变动申请：" + change.path("doc_no").asText();
    }

    private void authorize(UUID id, UUID actor) {
        if (!permissions.has(actor, "asset:change:execute")) throw denied();
        access.requireWrite(docType(), id);
    }

    private UserPrincipal principal() {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null
                || !auth.isAuthenticated()
                || !(auth.getPrincipal() instanceof UserPrincipal user)
                || user.userId() == null) throw denied();
        return user;
    }

    private BizException denied() {
        return new BizException(CommonErrors.ACCESS_DENIED);
    }

    private BizException invalid() {
        return new BizException(AssetErrors.EQUIPMENT_CHANGE_ACTION_INVALID);
    }

    private record Proof(
            JsonNode action, JsonNode application, boolean sameSource, boolean validPhase) {}
}
