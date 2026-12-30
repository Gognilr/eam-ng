package com.plant.eam.maint.app;

import static com.plant.eam.maint.app.WorkOrderService.*;

import com.plant.eam.asset.api.*;
import com.plant.eam.authz.api.*;
import com.plant.eam.maint.api.WorkOrderApi;
import com.plant.eam.maint.spi.RepairSource;
import java.time.*;
import java.util.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import tools.jackson.databind.ObjectMapper;

@Service
@Transactional(propagation = Propagation.MANDATORY)
class SourceOrders implements WorkOrderApi {
    private static final int SYMPTOM_LENGTH = 500;

    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final ObjectProvider<RepairSource> sources;
    private final WorkOrderService orders;
    private final EquipmentOccurrenceApi occurrences;
    private final EquipmentArchiveApi archive;
    private final DataScopeChecker access;
    private final Clock clock;

    SourceOrders(
            JdbcTemplate db,
            ObjectMapper json,
            ObjectProvider<RepairSource> sources,
            WorkOrderService orders,
            EquipmentOccurrenceApi occurrences,
            EquipmentArchiveApi archive,
            DataScopeChecker access,
            Clock clock) {
        this.db = db;
        this.json = json;
        this.sources = sources;
        this.orders = orders;
        this.occurrences = occurrences;
        this.archive = archive;
        this.access = access;
        this.clock = clock;
    }

    public UUID createDraftFromSource(Request key) {
        var original = sources.getObject().resolve(key, false);
        var actor = orders.principal();
        var now = OffsetDateTime.now(clock);
        db.update(
                """
                insert into maint.wo_source_draft(created_at,created_by,updated_at,updated_by,
                    anomaly_id,branch_id,occurrence_id,original)
                values(?,?,?,?,?,?,?,cast(? as jsonb)) on conflict(branch_id) do nothing
                """,
                now,
                actor.userId(),
                now,
                actor.userId(),
                key.anomalyId(),
                key.branchId(),
                key.occurrenceId(),
                json.writeValueAsString(original));
        return db.queryForObject(
                """
                select id from maint.wo_source_draft where anomaly_id=? and branch_id=? for update
                """,
                UUID.class,
                key.anomalyId(),
                key.branchId());
    }

    public Result createAndSubmit(Request key) {
        var u = orders.actor();
        var provider = sources.getObject();
        var src = provider.resolve(key, true);
        var draft = createDraftFromSource(key);
        var previous =
                db.queryForObject(
                        "select wo_id from maint.wo_source_draft where id=?", UUID.class, draft);
        if (previous != null) return visible(previous).orElseThrow(WorkOrderService::absent);
        if (src.equipment() == null || src.location() == null) throw missing("原设备和安装位置");
        var match = occurrences.require(src.equipment(), src.location(), src.occurred());
        var asset = archive.get(src.equipment());
        if (!Objects.equals(match.ownerOrgId(), src.owner())
                || !Objects.equals(match.specialtyCode(), src.specialty())
                || !Objects.equals(match.domainCode(), src.domain())
                || !Objects.equals(asset.unitId(), src.unit())
                || !Objects.equals(asset.locationId(), src.location())) throw stale();
        var symptom =
                java.util.stream.Stream.of(src.phenomenon(), src.description())
                        .filter(v -> !blank(v))
                        .collect(java.util.stream.Collectors.joining(" "));
        if (blank(symptom)) symptom = "巡检异常，原读数见来源记录";
        if (symptom.length() > SYMPTOM_LENGTH) symptom = symptom.substring(0, 499);
        var report =
                new FaultReport(
                        src.equipment(),
                        src.location(),
                        match.installationId(),
                        src.occurred(),
                        symptom);
        var work =
                orders.create(
                        report,
                        src.emergency() ? "EMERGENCY" : "FAULT",
                        src.emergency() ? "EMERGENCY" : "INSP_ANOMALY",
                        src.priority());
        if (db.update(
                        """
                update maint.wo_source_draft set wo_id=?,confirmed=cast(? as jsonb),confirmed_by=?,
                    updated_at=?,updated_by=?,version=version+1 where id=? and wo_id is null
                """,
                        work.id(),
                        json.writeValueAsString(src),
                        u.userId(),
                        OffsetDateTime.now(clock),
                        u.userId(),
                        draft)
                != 1) throw stale();
        provider.prepared(key, draft, work.id());
        if (orders.readyToSubmit(work.id())) {
            work =
                    orders.act(
                            work.id(),
                            "submit",
                            new WorkCommand(
                                    work.version(),
                                    null,
                                    null,
                                    null,
                                    null,
                                    null,
                                    null,
                                    null,
                                    null));
        }
        return new Result(work.id(), work.docNo(), work.version(), work.status());
    }

    // 回写仅核验本单最新原动作，不提供单据数据，不要求审批后台任务冒用业务身份。
    public boolean proven(com.plant.eam.maint.api.WorkOrderProgress e) {
        return Boolean.TRUE.equals(
                db.queryForObject(
                        """
                select exists(select 1 from maint.wo_source_draft d join maint.work_order w on w.id=d.wo_id
                    join maint.wo_action a on a.wo_id=w.id and a.version=w.version and a.to_state=w.status
                    where d.anomaly_id=? and d.branch_id=? and w.id=? and w.equipment_id=? and w.doc_no=?
                      and w.version=? and w.status=? and a.acted_at=?)
                """,
                        Boolean.class,
                        e.anomalyId(),
                        e.branchId(),
                        e.workOrderId(),
                        e.equipmentId(),
                        e.docNo(),
                        e.version(),
                        e.status(),
                        e.at()));
    }

    @Transactional(readOnly = true)
    public Optional<Result> visible(UUID id) {
        if (!orders.mayView() || !access.canRead("WO", id)) return Optional.empty();
        return db
                .query(
                        "select equipment_id,location_id,doc_no,version,status from maint.work_order where id=?",
                        (r, n) ->
                                access.canRead("EQUIPMENT", r.getObject(1, UUID.class))
                                                && access.canRead(
                                                        "ASSET_LOCATION",
                                                        r.getObject(2, UUID.class))
                                        ? new Result(
                                                id, r.getString(3), r.getInt(4), r.getString(5))
                                        : null,
                        id)
                .stream()
                .filter(Objects::nonNull)
                .findFirst();
    }
}
