package com.plant.eam.maint.app;

import com.plant.eam.asset.api.EquipmentOccurrenceApi;
import com.plant.eam.authz.api.DataScopeChecker;
import com.plant.eam.common.module.*;
import com.plant.eam.maint.app.WorkOrderService.*;
import jakarta.validation.Validator;
import java.time.*;
import java.util.*;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

@Component
class WorkOrderSync implements BusinessReceiptHandler {
    private final WorkOrderService orders;
    private final WorkOrderReceiptStore store;
    private final EquipmentOccurrenceApi occurrences;
    private final DataScopeChecker access;
    private final ObjectMapper mapper;
    private final Validator validator;
    private final Clock clock;

    WorkOrderSync(
            WorkOrderService orders,
            WorkOrderReceiptStore store,
            EquipmentOccurrenceApi occurrences,
            DataScopeChecker access,
            ObjectMapper mapper,
            Validator validator,
            Clock clock) {
        this.orders = orders;
        this.store = store;
        this.occurrences = occurrences;
        this.access = access;
        this.mapper = mapper;
        this.validator = validator;
        this.clock = clock;
    }

    public String moduleCode() {
        return "maint";
    }

    public String operationCode() {
        return "maint.wo.report";
    }

    public Set<String> allowedDeviceKinds() {
        return Set.of("EX_PAD", "EX_PHONE");
    }

    public ScopeDecision validateScope(SyncExecutionContext ctx, Operation op) {
        boolean ok =
                store.available(ctx, op, "maint:wo:create")
                        && access.canRead("EQUIPMENT", op.entityId());
        return new ScopeDecision(ok, null, null);
    }

    public boolean mayReview(UUID uid, UUID entity, UUID op) {
        return store.review(uid, operationCode(), entity, op);
    }

    public boolean proves(
            UUID uid,
            UUID entity,
            UUID op,
            UUID owner,
            UUID device,
            String digest,
            String finding) {
        return store.proves(
                uid, operationCode(), entity, op, owner, device, digest, finding, "submit");
    }

    static Set<UUID> prerequisites(Operation op) {
        if (op.payload() == null || !op.payload().has("prerequisiteOpId")) return Set.of();
        try {
            return Set.of(UUID.fromString(op.payload().path("prerequisiteOpId").asText()));
        } catch (IllegalArgumentException e) {
            return Set.of();
        }
    }

    public Set<UUID> prerequisiteOperationIds(Operation op) {
        return prerequisites(op);
    }

    static Decision rejected() {
        return new Decision(Decision.Status.REJECTED, "COMMON-422", "原操作、附件或现场依据未通过核对");
    }

    public Decision applyBound(
            SyncExecutionContext ctx, Operation op, boolean suspect, String digest) {
        if (suspect
                || !op.fileIds().isEmpty()
                || op.payload() == null
                || !op.payload().isObject()
                || !validateScope(ctx, op).allowed()) return rejected();
        var input = op.payload().deepCopy();
        if (input.has("prerequisiteOpId") && prerequisites(op).isEmpty()) return rejected();
        ((tools.jackson.databind.node.ObjectNode) input).remove("prerequisiteOpId");
        if (!input.propertyNames()
                        .equals(
                                Set.of(
                                        "equipmentId",
                                        "locationId",
                                        "installationId",
                                        "occurredAt",
                                        "symptom"))
                || input.properties().stream().anyMatch(e -> !e.getValue().isTextual()))
            return rejected();
        FaultReport report;
        try {
            report = mapper.treeToValue(input, FaultReport.class);
        } catch (tools.jackson.core.JacksonException | IllegalArgumentException bad) {
            return rejected();
        }
        if (!validator.validate(report).isEmpty()
                || !report.equipmentId().equals(op.entityId())
                || !access.canRead("ASSET_LOCATION", report.locationId())
                || report.occurredAt().isAfter(OffsetDateTime.now(clock))) return rejected();
        var match =
                occurrences.find(report.equipmentId(), report.locationId(), report.occurredAt());
        if (match.isEmpty()
                || !match.get().installationId().equals(report.installationId())
                || Set.of("PENDING_SCRAP", "SCRAPPED").contains(match.get().useStatus()))
            return rejected();
        var created = orders.create(report);
        var saved =
                orders.act(
                        created.id(),
                        "submit",
                        new WorkCommand(
                                created.version(), null, null, null, null, null, null, null, null));
        store.save(ctx, op, digest, saved);
        return new Decision(Decision.Status.APPLIED, null, "已受理工单 " + saved.docNo());
    }
}
