package com.plant.eam.asset.app;

import com.plant.eam.approval.api.*;
import com.plant.eam.asset.api.*;
import com.plant.eam.asset.domain.AssetErrors;
import com.plant.eam.asset.spi.EquipmentBusinessSourceProvider.*;
import com.plant.eam.common.*;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.NoDataScope;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import org.springframework.transaction.support.*;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Q-584/585：本次报废占用、恢复和执行；全部加入调用方真实事务。 */
@Service
@Transactional(propagation = Propagation.MANDATORY)
@NoDataScope(reason = "Q-584/585真实阶段来源证明、设备父锁及实时WRITE；自有报废占用和位置完整冻结")
public class EquipmentScrapLifecycle {
    // hardcode-ok: Q-584负责人确认的报废准入状态骨架。
    private static final Set<String> ELIGIBLE =
            Set.of("RUNNING", "STANDBY", "UNDER_REPAIR", "OUTSOURCED", "IDLE", "SEALED");
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    private final Ids ids;
    private final Clock clock;
    private final EquipmentScrapSource sources;
    private final EquipmentBusinessWriteApi writes;
    private final EquipmentInstallationWriteApi installations;

    public EquipmentScrapLifecycle(
            JdbcTemplate jdbc,
            ObjectMapper mapper,
            Ids ids,
            Clock clock,
            EquipmentScrapSource sources,
            EquipmentBusinessWriteApi writes,
            EquipmentInstallationWriteApi installations) {
        this.jdbc = jdbc;
        this.mapper = mapper;
        this.ids = ids;
        this.clock = clock;
        this.sources = sources;
        this.writes = writes;
        this.installations = installations;
    }

    public void requireReady(JsonNode change) {
        sources.requireRestorer(uuid(change, "id"), uuid(change, "equipment_id"));
    }

    public void submit(JsonNode change) {
        UUID id = uuid(change, "id"), equipment = uuid(change, "equipment_id");
        var e = lockEquipment(equipment);
        var position = lockPosition(e);
        if (!ELIGIBLE.contains(e.path("use_status").asText())
                || !e.path("use_status").equals(change.path("status_before"))
                || !Objects.equals(uuid(e, "location_id"), uuid(change, "from_location_id"))
                || !Objects.equals(uuid(e, "owner_org_id"), uuid(change, "from_owner_org_id"))
                || !e.path("specialty_code").equals(change.path("specialty_code"))
                || !e.path("domain_code").equals(change.path("domain_code"))
                || change.hasNonNull("to_location_id")
                || change.hasNonNull("to_owner_org_id")
                || change.hasNonNull("status_after")) throw invalid();
        if (!rows(
                        "select to_jsonb(c) from asset.scrap_claim c where equipment_id=? and released_at is null for update",
                        equipment)
                .isEmpty()) throw invalid();
        sources.requireRestorer(id, equipment);
        var now = now();
        // 来源先核真实在线身份/权限，再以其actor写占用，不能借客户端声明。
        var request =
                sources.prepare(
                        change,
                        "SUBMIT",
                        "PENDING_APPROVAL",
                        now,
                        WriteKind.USE_STATUS,
                        statusPayload("PENDING_SCRAP", change),
                        null,
                        null);
        var actor = sources.authorization(request).orElseThrow().actorId();
        UUID claimId = ids.newId();
        jdbc.update(
                """
            insert into asset.scrap_claim(id,created_at,created_by,change_id,equipment_id,source_version,submitted_at,equipment_snapshot)
            values(?,?,?,?,?,?,?,cast(? as jsonb))
            """,
                claimId,
                now,
                actor,
                id,
                equipment,
                change.path("version").asInt(),
                now,
                e.toString());
        var claim =
                rows("select to_jsonb(c) from asset.scrap_claim c where id=?", claimId).getFirst();
        writes.setUseStatus(request);
        verifyClaim(claim);
        freeze(equipment, e, position);
    }

    public record Recovery(UUID actorId, String operatorName) {}

    public Recovery restore(
            JsonNode change, String target, ApprovalCompletionProofApi.Proof proof, UUID instance) {
        UUID equipment = uuid(change, "equipment_id");
        var e = lockEquipment(equipment);
        var position = lockPosition(e);
        var claim = activeClaim(change, e);
        String old = claim.path("equipment_snapshot").path("use_status").asText();
        var request =
                sources.prepare(
                        change,
                        proof == null ? "CANCEL_RESTORE" : "RESTORE",
                        target,
                        now(),
                        WriteKind.USE_STATUS,
                        statusPayload(old, change),
                        proof,
                        instance);
        var auth = sources.authorization(request).orElseThrow();
        writes.setUseStatus(request);
        verifyClaim(claim);
        release(claim, request, auth.actorId());
        freeze(equipment, e, position);
        return new Recovery(auth.actorId(), auth.operatorName());
    }

    public void execute(JsonNode change, OffsetDateTime executedAt) {
        if (executedAt == null || executedAt.toInstant().isAfter(clock.instant())) throw invalid();
        executedAt = executedAt.truncatedTo(ChronoUnit.MICROS);
        UUID equipment = uuid(change, "equipment_id");
        var e = lockEquipment(equipment);
        var position = lockPosition(e);
        var claim = activeClaim(change, e);
        if (executedAt
                .toInstant()
                .isBefore(OffsetDateTime.parse(claim.path("submitted_at").asText()).toInstant()))
            throw invalid();
        var payload =
                mapper.createObjectNode()
                        .put("change_type", "SCRAP")
                        .put("status_before", "PENDING_SCRAP")
                        .put("executedAt", executedAt.toInstant().toString());
        payload.set("from_location_id", e.get("location_id"));
        payload.set("from_owner_org_id", e.get("owner_org_id"));
        payload.putNull("to_location_id");
        payload.putNull("to_owner_org_id");
        var request =
                sources.prepare(
                        change,
                        "SCRAP_EXECUTE",
                        "DONE",
                        executedAt,
                        WriteKind.SCRAP,
                        payload,
                        null,
                        null);
        var actor = sources.authorization(request).orElseThrow().actorId();
        installations.execute(request);
        verifyClaim(claim);
        release(claim, request, actor);
        freeze(equipment, e, position);
    }

    private JsonNode activeClaim(JsonNode change, JsonNode equipment) {
        var claims =
                rows(
                        "select to_jsonb(c) from asset.scrap_claim c where equipment_id=? and released_at is null for update",
                        uuid(change, "equipment_id"));
        if (claims.size() != 1) throw invalid();
        var claim = claims.getFirst();
        if (!Objects.equals(uuid(claim, "change_id"), uuid(change, "id"))
                || !"PENDING_SCRAP".equals(equipment.path("use_status").asText())) throw invalid();
        var bindings =
                rows(
                        "select to_jsonb(b) from asset.equipment_change_approval b where change_id=? order by source_version desc",
                        uuid(change, "id"));
        if (bindings.isEmpty()
                || bindings.getFirst().path("source_version").asInt()
                        != claim.path("source_version").asInt()) throw invalid();
        var snapshot = claim.path("equipment_snapshot");
        for (String field :
                List.of(
                        "location_id",
                        "owner_org_id",
                        "tag_no",
                        "unit_id",
                        "specialty_code",
                        "domain_code"))
            if (!equipment.path(field).equals(snapshot.path(field))) throw invalid();
        return claim;
    }

    private void release(JsonNode claim, Request request, UUID actor) {
        var now = now();
        if (jdbc.update(
                        """
            update asset.scrap_claim set released_at=?,release_action_id=?,updated_at=?,updated_by=?,version=version+1
            where id=? and released_at is null and version=?
            """,
                        now,
                        request.actionInstanceId(),
                        now,
                        actor,
                        uuid(claim, "id"),
                        claim.path("version").asInt())
                != 1) throw invalid();
    }

    private JsonNode statusPayload(String status, JsonNode change) {
        return mapper.createObjectNode()
                .put("status", status)
                .put("reason", "设备报废申请：" + change.path("doc_no").asText());
    }

    private JsonNode lockEquipment(UUID id) {
        var result = rows("select to_jsonb(e) from asset.equipment e where id=? for update", id);
        if (result.size() != 1) throw new BizException(CommonErrors.NOT_FOUND);
        return result.getFirst();
    }

    private List<JsonNode> lockPosition(JsonNode original) {
        UUID location = uuid(original, "location_id");
        var position =
                location == null
                        ? List.<JsonNode>of()
                        : rows(
                                "select to_jsonb(l) from asset.location l where id=? for update",
                                location);
        if (location != null && position.size() != 1) throw invalid();
        return position;
    }

    private void verifyClaim(JsonNode claim) {
        if (!List.of(claim)
                .equals(
                        rows(
                                "select to_jsonb(c) from asset.scrap_claim c where id=?",
                                uuid(claim, "id"))))
            throw new BizException(CommonErrors.VERSION_CONFLICT);
    }

    private void freeze(UUID id, JsonNode original, List<JsonNode> position) {
        UUID location = uuid(original, "location_id");
        var frozen = snapshot(id);
        Runnable verify =
                () -> {
                    if (!frozen.equals(snapshot(id))
                            || (location != null
                                    && !position.equals(
                                            rows(
                                                    "select to_jsonb(l) from asset.location l where id=?",
                                                    location))))
                        throw new BizException(CommonErrors.VERSION_CONFLICT);
                };
        verify.run();
        TransactionSynchronizationManager.registerSynchronization(
                new TransactionSynchronization() {
                    @Override
                    public void beforeCommit(boolean readOnly) {
                        if (readOnly) throw invalid();
                        verify.run();
                    }
                });
    }

    private List<List<JsonNode>> snapshot(UUID id) {
        return List.of(
                rows("select to_jsonb(e) from asset.equipment e where id=?", id),
                rows(
                        "select to_jsonb(c) from asset.scrap_claim c where equipment_id=? order by id",
                        id));
    }

    private List<JsonNode> rows(String sql, UUID id) {
        // sql-ok: Q-584仅本类固定SQL，所有编号绑定，无外部SQL片段。
        return jdbc.query(sql, (rs, n) -> mapper.readTree(rs.getString(1)), id);
    }

    private UUID uuid(JsonNode row, String field) {
        return row.hasNonNull(field) ? UUID.fromString(row.path(field).asText()) : null;
    }

    private OffsetDateTime now() {
        return OffsetDateTime.now(clock).truncatedTo(ChronoUnit.MICROS);
    }

    private BizException invalid() {
        return new BizException(AssetErrors.EQUIPMENT_CHANGE_ACTION_INVALID);
    }
}
