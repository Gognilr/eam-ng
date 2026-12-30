package com.plant.eam.asset.app;

import com.plant.eam.asset.spi.EquipmentBusinessSourceProvider.Request;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.Ids;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.NoDataScope;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.function.Function;
import java.util.function.Supplier;
import org.springframework.context.annotation.Lazy;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.*;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Q-548：asset内部业务写回事务/幂等协调，不提供HTTP或推断来源业务规则。 */
@Service
@NoDataScope(reason = "Q-548：来源回执核实时设备WRITE；设备父锁与幂等登记固定绑定SQL，同事务提交前回读")
public class EquipmentBusinessWriteCoordinator {
    private final JdbcTemplate jdbc;
    private final EquipmentBusinessSourceGuard source;
    private final Ids ids;
    private final Clock clock;
    private final ObjectMapper mapper;

    public EquipmentBusinessWriteCoordinator(
            JdbcTemplate jdbc,
            @Lazy EquipmentBusinessSourceGuard source,
            Ids ids,
            Clock clock,
            ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.source = source;
        this.ids = ids;
        this.clock = clock;
        this.mapper = mapper;
    }

    public record Outcome(JsonNode result, boolean replayed) {
        public Outcome {
            result = result == null ? null : result.deepCopy();
        }

        @Override
        public JsonNode result() {
            return result == null ? null : result.deepCopy();
        }
    }

    @Transactional
    public Outcome execute(Request request, Supplier<JsonNode> write) {
        if (write == null) throw new BizException(CommonErrors.BAD_REQUEST);
        return coordinate(request, ignored -> write.get());
    }

    /** Q-550：正式业务写服务只消费同次协调实际核验的来源授权，不再自报操作者。 */
    @Transactional
    public Outcome executeAuthorized(
            Request request, Function<EquipmentBusinessSourceGuard.Receipt, JsonNode> write) {
        if (write == null) throw new BizException(CommonErrors.BAD_REQUEST);
        return coordinate(request, write);
    }

    private Outcome coordinate(
            Request request, Function<EquipmentBusinessSourceGuard.Receipt, JsonNode> write) {
        var authorized = source.require(request);
        UUID equipment = request.equipmentId();
        var parents =
                rows("select to_jsonb(e) from asset.equipment e where id=? for update", equipment);
        if (parents.size() != 1) throw new BizException(CommonErrors.NOT_FOUND);
        authorized.verify();
        var existing =
                jdbc.query(
                        """
            select id,payload=cast(? as jsonb) as same_payload,result::text from asset.business_write_receipt
            where source_doc_type=? and source_doc_id=? and action_instance_id=? and equipment_id=? and write_kind=?
            """,
                        (rs, n) ->
                                new Existing(
                                        rs.getObject("id", UUID.class),
                                        rs.getBoolean("same_payload"),
                                        mapper.readTree(rs.getString("result"))),
                        request.payload().toString(),
                        request.docType(),
                        request.docId(),
                        request.actionInstanceId(),
                        equipment,
                        request.kind().name());
        if (existing.size() > 1) throw conflict();
        UUID receiptId;
        JsonNode result;
        boolean replayed = !existing.isEmpty();
        if (replayed) {
            var previous = existing.getFirst();
            if (!previous.samePayload()) throw conflict();
            receiptId = previous.id();
            result = previous.result();
        } else {
            result = write.apply(authorized);
            if (result == null || !result.isObject())
                throw new BizException(CommonErrors.INTERNAL_ERROR);
            result = result.deepCopy();
            authorized.verify();
            receiptId = ids.newId();
            var at = OffsetDateTime.now(clock).truncatedTo(ChronoUnit.MICROS);
            jdbc.update(
                    """
                insert into asset.business_write_receipt(id,created_at,created_by,source_doc_type,source_doc_id,
                    action_instance_id,equipment_id,write_kind,payload,result) values(?,?,?,?,?,?,?,?,cast(? as jsonb),cast(? as jsonb))
                """,
                    receiptId,
                    at,
                    authorized.authorization().actorId(),
                    request.docType(),
                    request.docId(),
                    request.actionInstanceId(),
                    equipment,
                    request.kind().name(),
                    request.payload().toString(),
                    result.toString());
        }
        var frozen = snapshot(equipment, receiptId);
        Runnable verify =
                () -> {
                    authorized.verify();
                    if (!frozen.equals(snapshot(equipment, receiptId))) throw conflict();
                };
        verify.run();
        TransactionSynchronizationManager.registerSynchronization(
                new TransactionSynchronization() {
                    @Override
                    public void beforeCommit(boolean readOnly) {
                        if (readOnly) throw new BizException(CommonErrors.ACCESS_DENIED);
                        verify.run();
                    }
                });
        return new Outcome(result, replayed);
    }

    private record Existing(UUID id, boolean samePayload, JsonNode result) {}

    private List<List<JsonNode>> snapshot(UUID equipment, UUID receiptId) {
        return List.of(
                rows("select to_jsonb(e) from asset.equipment e where id=?", equipment),
                rows(
                        "select to_jsonb(e) from asset.equipment_event e where equipment_id=? order by id",
                        equipment),
                rows(
                        "select to_jsonb(h) from asset.install_hist h where equipment_id=? order by id",
                        equipment),
                rows(
                        "select to_jsonb(s) from asset.equipment_sub_row s where equipment_id=? order by id",
                        equipment),
                rows(
                        "select to_jsonb(r) from asset.business_write_receipt r where id=?",
                        receiptId));
    }

    private List<JsonNode> rows(String sql, UUID id) {
        // sql-ok: Q-548仅接本类固定SQL常量，所有编号参数绑定，无外部SQL片段。
        return jdbc.query(sql, (rs, n) -> mapper.readTree(rs.getString(1)), id);
    }

    private BizException conflict() {
        return new BizException(CommonErrors.VERSION_CONFLICT);
    }
}
