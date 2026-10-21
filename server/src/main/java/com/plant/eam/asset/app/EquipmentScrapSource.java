package com.plant.eam.asset.app;

import com.plant.eam.approval.api.ApprovalCompletionProofApi;
import com.plant.eam.asset.domain.AssetErrors;
import com.plant.eam.asset.spi.EquipmentBusinessSourceProvider.*;
import com.plant.eam.authz.api.*;
import com.plant.eam.common.*;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.*;
import com.plant.eam.config.api.ParamApi;
import com.plant.eam.iam.api.BackgroundActorApi;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.*;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Q-584/585：真实报废阶段来源及事务内后台执行实例；仅由本模块生命周期命令调用。 */
@Component
@NoDataScope(reason = "Q-584/585固定自有表绑定SQL；真实在线身份或IAM事务证明、申请与设备实时WRITE、审批事实/绑定及实际执行记录")
public class EquipmentScrapSource {
    // hardcode-ok: equipment_event.operator_name既有列容量，不是业务阈值。
    private static final int OPERATOR_LIMIT = 50;
    static final String ACTOR_PARAMETER = "asset.change.restore-actor-id";
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    private final Ids ids;
    private final Clock clock;
    private final ParamApi params;
    private final BackgroundActorApi actors;
    private final PermissionApi permissions;
    private final UserScopeApi scopes;
    private final List<DocScopeApi> owners;

    public EquipmentScrapSource(
            JdbcTemplate jdbc,
            ObjectMapper mapper,
            Ids ids,
            Clock clock,
            ParamApi params,
            BackgroundActorApi actors,
            PermissionApi permissions,
            UserScopeApi scopes,
            List<DocScopeApi> owners) {
        this.jdbc = jdbc;
        this.mapper = mapper;
        this.ids = ids;
        this.clock = clock;
        this.params = params;
        this.actors = actors;
        this.permissions = permissions;
        this.scopes = scopes;
        this.owners = List.copyOf(owners);
    }

    void requireRestorer(UUID changeId, UUID equipment) {
        writable();
        String configured;
        try {
            configured = params.requiredValue(ACTOR_PARAMETER);
        } catch (RuntimeException failure) {
            throw new BizException(AssetErrors.EQUIPMENT_CHANGE_SCRAP_STATUS_UNAVAILABLE);
        }
        UUID actor;
        try {
            actor = UUID.fromString(configured);
        } catch (IllegalArgumentException failure) {
            throw new BizException(AssetErrors.EQUIPMENT_CHANGE_SCRAP_STATUS_UNAVAILABLE);
        }
        var proof = actors.prove(actor);
        Runnable verify =
                () -> {
                    proof.verify();
                    if (!configured.equals(params.requiredValue(ACTOR_PARAMETER))
                            || !permissions.has(actor, "asset:change:restore")) throw denied();
                    requireScope(actor, "EQUIP_CHANGE", changeId);
                    requireScope(actor, "EQUIPMENT", equipment);
                };
        verify.run();
        TransactionSynchronizationManager.registerSynchronization(
                new TransactionSynchronization() {
                    @Override
                    public void beforeCommit(boolean readOnly) {
                        verify.run();
                    }
                });
    }

    Request prepare(
            JsonNode change,
            String action,
            String finalState,
            OffsetDateTime executedAt,
            WriteKind kind,
            JsonNode payload,
            ApprovalCompletionProofApi.Proof completion,
            UUID instanceId) {
        writable();
        UUID changeId = uuid(change, "id"), equipment = uuid(change, "equipment_id");
        if (!"SCRAP".equals(change.path("change_type").asText())) throw denied();
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        BackgroundActorApi.Proof identity = null;
        UUID actor;
        String name;
        String configured = null;
        if (completion != null) {
            if (authentication != null) throw denied();
            configured = params.requiredValue(ACTOR_PARAMETER);
            try {
                actor = UUID.fromString(configured);
            } catch (IllegalArgumentException failure) {
                throw denied();
            }
            identity = actors.prove(actor);
            name = identity.operatorName();
            completion.verify();
        } else {
            if (authentication == null
                    || !authentication.isAuthenticated()
                    || !(authentication.getPrincipal() instanceof UserPrincipal user))
                throw denied();
            actor = user.userId();
            name = user.getUsername();
        }
        if (name == null || name.isBlank() || name.length() > OPERATOR_LIMIT) throw denied();
        String permission =
                completion != null
                        ? "asset:change:restore"
                        : ("SCRAP_EXECUTE".equals(action)
                                ? "asset:change:execute"
                                : "asset:change:apply");
        UUID execution = completion == null ? null : ids.newId();
        OffsetDateTime at = OffsetDateTime.now(clock).truncatedTo(ChronoUnit.MICROS);
        if (execution != null)
            jdbc.update(
                    """
            insert into asset.scrap_execution(id,change_id,source_version,instance_id,completion_id,actor_id,operator_name,action_code,executed_at,result)
            values(?,?,?,?,?,?,?,?,?,'RESTORED')
            """,
                    execution,
                    changeId,
                    change.path("version").asInt(),
                    instanceId,
                    completion.completionId(),
                    actor,
                    name,
                    action,
                    at);
        UUID actionId = ids.newId();
        jdbc.update(
                """
            insert into asset.equipment_change_action(id,created_at,created_by,change_id,equipment_id,source_version,action_code,executed_at,operator_name,payload,source_snapshot)
            values(?,?,?,?,?,?,?,?,?,cast(? as jsonb),cast(? as jsonb))
            """,
                actionId,
                at,
                actor,
                changeId,
                equipment,
                change.path("version").asInt(),
                action,
                executedAt,
                name,
                payload.toString(),
                change.toString());
        Request request = new Request("EQUIP_CHANGE", changeId, actionId, equipment, kind, payload);
        var context =
                new Context(
                        request,
                        change,
                        finalState,
                        executedAt,
                        actor,
                        name,
                        execution,
                        authentication,
                        identity,
                        completion,
                        configured,
                        permission);
        TransactionSynchronizationManager.registerSynchronization(context);
        context.verify(false);
        return request;
    }

    Optional<Authorization> authorization(Request request) {
        writable();
        var matching =
                TransactionSynchronizationManager.getSynchronizations().stream()
                        .filter(
                                s ->
                                        s instanceof Context c
                                                && c.request
                                                        .actionInstanceId()
                                                        .equals(request.actionInstanceId()))
                        .map(s -> (Context) s)
                        .toList();
        if (matching.isEmpty()) return replay(request);
        if (matching.size() != 1 || !matching.getFirst().request.equals(request)) throw denied();
        var c = matching.getFirst();
        c.verify(false);
        return Optional.of(
                new Authorization(
                        request, c.actor, c.name, c.change.path("doc_no").asText(), c.execution));
    }

    /** 仅回放已实际完成且有协调器回执的在线报废动作，不反向制造后台执行身份。 */
    private Optional<Authorization> replay(Request request) {
        var actions =
                rows(
                        "select to_jsonb(a) from asset.equipment_change_action a where id=? for share",
                        request.actionInstanceId());
        if (actions.size() != 1) return Optional.empty();
        var action = actions.getFirst();
        String code = action.path("action_code").asText();
        if (!Set.of("SUBMIT", "CANCEL_RESTORE", "SCRAP_EXECUTE").contains(code))
            return Optional.empty();
        if (!Objects.equals(uuid(action, "change_id"), request.docId())
                || !Objects.equals(uuid(action, "equipment_id"), request.equipmentId()))
            throw denied();
        if (!action.path("payload").equals(request.payload()))
            throw new BizException(CommonErrors.VERSION_CONFLICT);
        WriteKind expected = "SCRAP_EXECUTE".equals(code) ? WriteKind.SCRAP : WriteKind.USE_STATUS;
        if (request.kind() != expected || !"EQUIP_CHANGE".equals(request.docType())) throw denied();
        var receipts =
                jdbc.queryForList(
                        """
            select id from asset.business_write_receipt where source_doc_type='EQUIP_CHANGE' and source_doc_id=?
                and action_instance_id=? and equipment_id=? and write_kind=? and payload=cast(? as jsonb)
            """,
                        UUID.class,
                        request.docId(),
                        request.actionInstanceId(),
                        request.equipmentId(),
                        expected.name(),
                        request.payload().toString());
        if (receipts.size() != 1) throw denied();
        var auth = SecurityContextHolder.getContext().getAuthentication();
        UUID actor = uuid(action, "created_by");
        if (auth == null
                || !auth.isAuthenticated()
                || !(auth.getPrincipal() instanceof UserPrincipal user)
                || !actor.equals(user.userId())
                || !action.path("operator_name").asText().equals(user.getUsername()))
            throw denied();
        String target =
                switch (code) {
                    case "SUBMIT" -> "PENDING_APPROVAL";
                    case "CANCEL_RESTORE" -> "CANCELLED";
                    case "SCRAP_EXECUTE" -> "DONE";
                    default -> throw denied();
                };
        var original = action.path("source_snapshot");
        if (!"SCRAP".equals(original.path("change_type").asText())) throw denied();
        var context =
                new Context(
                        request,
                        original,
                        target,
                        OffsetDateTime.parse(action.path("executed_at").asText()),
                        actor,
                        user.getUsername(),
                        null,
                        auth,
                        null,
                        null,
                        null,
                        "SCRAP_EXECUTE".equals(code)
                                ? "asset:change:execute"
                                : "asset:change:apply");
        TransactionSynchronizationManager.registerSynchronization(context);
        context.verify(true);
        var claims =
                rows(
                        "select to_jsonb(c) from asset.scrap_claim c where equipment_id=? order by id",
                        request.equipmentId());
        TransactionSynchronizationManager.registerSynchronization(
                new TransactionSynchronization() {
                    @Override
                    public void beforeCommit(boolean readOnly) {
                        if (!claims.equals(
                                rows(
                                        "select to_jsonb(c) from asset.scrap_claim c where equipment_id=? order by id",
                                        request.equipmentId()))) throw denied();
                    }
                });
        return Optional.of(
                new Authorization(
                        request,
                        actor,
                        user.getUsername(),
                        original.path("doc_no").asText(),
                        null));
    }

    private final class Context implements TransactionSynchronization {
        final Request request;
        final JsonNode change;
        final String finalState;
        final OffsetDateTime executedAt;
        final UUID actor, execution;
        final String name, configured, permission;
        final Authentication authentication;
        final BackgroundActorApi.Proof identity;
        final ApprovalCompletionProofApi.Proof completion;
        final List<JsonNode> actionRows, executionRows, bindings;

        Context(
                Request request,
                JsonNode change,
                String finalState,
                OffsetDateTime executedAt,
                UUID actor,
                String name,
                UUID execution,
                Authentication authentication,
                BackgroundActorApi.Proof identity,
                ApprovalCompletionProofApi.Proof completion,
                String configured,
                String permission) {
            this.request = request;
            this.change = change.deepCopy();
            this.finalState = finalState;
            this.executedAt = executedAt;
            this.actor = actor;
            this.name = name;
            this.execution = execution;
            this.authentication = authentication;
            this.identity = identity;
            this.completion = completion;
            this.configured = configured;
            this.permission = permission;
            actionRows =
                    rows(
                            "select to_jsonb(a) from asset.equipment_change_action a where id=?",
                            request.actionInstanceId());
            executionRows =
                    execution == null
                            ? List.of()
                            : rows(
                                    "select to_jsonb(x) from asset.scrap_execution x where id=?",
                                    execution);
            bindings =
                    rows(
                            "select to_jsonb(b) from asset.equipment_change_approval b where change_id=? order by source_version",
                            request.docId());
        }

        void verify(boolean finalOnly) {
            writable();
            if (!TransactionSynchronizationManager.getSynchronizations().contains(this)
                    || SecurityContextHolder.getContext().getAuthentication() != authentication)
                throw denied();
            if (identity != null) {
                identity.verify();
                completion.verify();
                if (!configured.equals(params.requiredValue(ACTOR_PARAMETER))) throw denied();
            } else if (authentication == null
                    || !authentication.isAuthenticated()
                    || !(authentication.getPrincipal() instanceof UserPrincipal u)
                    || !actor.equals(u.userId())
                    || !name.equals(u.getUsername())) throw denied();
            if (!permissions.has(actor, permission)) throw denied();
            requireScope(actor, "EQUIP_CHANGE", request.docId());
            requireScope(actor, "EQUIPMENT", request.equipmentId());
            var current =
                    rows(
                            "select to_jsonb(c) from asset.equipment_change c where id=?",
                            request.docId());
            if (current.size() != 1) throw denied();
            var c = current.getFirst();
            var expected = change.deepCopy();
            var projected = mapper.readTree(c.toString());
            for (String field :
                    List.of("status", "version", "updated_at", "updated_by", "executed_at")) {
                ((tools.jackson.databind.node.ObjectNode) expected).remove(field);
                ((tools.jackson.databind.node.ObjectNode) projected).remove(field);
            }
            boolean initial = change.equals(c);
            boolean after =
                    finalState.equals(c.path("status").asText())
                            && c.path("version").asInt() == change.path("version").asInt() + 1;
            if (after) {
                if (!actor.equals(uuid(c, "updated_by"))) throw denied();
                if ("DONE".equals(finalState)
                        && (!c.hasNonNull("executed_at")
                                || !executedAt
                                        .toInstant()
                                        .equals(
                                                OffsetDateTime.parse(c.path("executed_at").asText())
                                                        .toInstant()))) throw denied();
            }
            if (!expected.equals(projected)
                    || !(after || (!finalOnly && initial))
                    || !actionRows.equals(
                            rows(
                                    "select to_jsonb(a) from asset.equipment_change_action a where id=?",
                                    request.actionInstanceId()))
                    || (execution != null
                            && !executionRows.equals(
                                    rows(
                                            "select to_jsonb(x) from asset.scrap_execution x where id=?",
                                            execution)))) throw denied();
            // 本次提交的start已返回真实绑定；从来源生成到提交，全部绑定均须保持。
            if (!bindings.equals(
                    rows(
                            "select to_jsonb(b) from asset.equipment_change_approval b where change_id=? order by source_version",
                            request.docId()))) throw denied();
        }

        @Override
        public void beforeCommit(boolean readOnly) {
            verify(true);
        }
    }

    private void requireScope(UUID actor, String type, UUID id) {
        var providers = owners.stream().filter(p -> type.equals(p.docType())).toList();
        if (providers.size() != 1) throw denied();
        var before = scopes.scopeOf(actor, type, true);
        var document =
                providers
                        .getFirst()
                        .scopeOf(id)
                        .orElseThrow(() -> new BizException(CommonErrors.NOT_FOUND));
        var after = scopes.scopeOf(actor, type, true);
        for (var scope : Arrays.asList(before, after)) {
            if (scope == null || !actor.equals(scope.userId()) || !type.equals(scope.docType()))
                throw denied();
            if (!scope.includesDocument(id, document, true))
                throw new BizException(CommonErrors.NOT_FOUND);
        }
    }

    private List<JsonNode> rows(String sql, UUID id) {
        // sql-ok: Q-585仅本类固定SQL，所有编号绑定，无外部片段。
        return jdbc.query(sql, (rs, n) -> mapper.readTree(rs.getString(1)), id);
    }

    private UUID uuid(JsonNode row, String field) {
        return row.hasNonNull(field) ? UUID.fromString(row.path(field).asText()) : null;
    }

    private void writable() {
        if (!TransactionSynchronizationManager.isActualTransactionActive()
                || !TransactionSynchronizationManager.isSynchronizationActive()
                || TransactionSynchronizationManager.isCurrentTransactionReadOnly()) throw denied();
    }

    private BizException denied() {
        return new BizException(CommonErrors.ACCESS_DENIED);
    }
}
