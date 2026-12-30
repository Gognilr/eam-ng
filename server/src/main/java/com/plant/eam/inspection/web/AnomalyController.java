package com.plant.eam.inspection.web;

import static com.plant.eam.inspection.api.AnomalyModel.*;

import com.plant.eam.common.PageResult;
import com.plant.eam.inspection.api.InspectionModel.Severity;
import com.plant.eam.inspection.app.AnomalyCommandService;
import com.plant.eam.inspection.app.AnomalyQueryService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.time.OffsetDateTime;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/inspection/anomalies")
@Tag(name = "inspection")
public class AnomalyController {
    private final AnomalyQueryService query;
    private final AnomalyCommandService commands;

    public AnomalyController(AnomalyQueryService query, AnomalyCommandService commands) {
        this.query = query;
        this.commands = commands;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('inspection:anomaly:view')")
    @Operation(operationId = "inspection_anomaly_list", summary = "按可见实物、属地、测点和任一次发现时刻查询异常，起含止不含")
    public PageResult<AnomalySummary> list(
            @RequestParam(required = false) UUID ownerOrgId,
            @RequestParam(required = false) UUID unitId,
            @RequestParam(required = false) UUID equipmentId,
            @RequestParam(required = false) UUID checkItemId,
            @RequestParam(required = false) String pointCode,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) Severity level,
            @RequestParam(required = false) OffsetDateTime from,
            @RequestParam(required = false) OffsetDateTime to,
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return query.list(
                ownerOrgId,
                unitId,
                equipmentId,
                checkItemId,
                pointCode,
                status,
                level,
                from,
                to,
                keyword,
                page,
                size);
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAuthority('inspection:anomaly:view')")
    @Operation(operationId = "inspection_anomaly_detail", summary = "查询每次发现、处置历史、复查期限和可见关联分支")
    public AnomalyDetail detail(@PathVariable UUID id) {
        return query.detail(id);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('inspection:anomaly:report')")
    @Operation(operationId = "inspection_anomaly_report", summary = "上报异常，紧急可仅报位置，回执只表示已登记")
    public AnomalyReceipt report(
            @RequestHeader(value = "Idempotency-Key", required = false) UUID key,
            @Valid @RequestBody AnomalyReport request) {
        return commands.report(key, request);
    }

    @PostMapping("/{id}/actions/to-repair")
    @PreAuthorize("hasAuthority('inspection:anomaly:handle')")
    @Operation(operationId = "inspection_anomaly_to_repair", summary = "核对来源并转报修，正式提交后关联")
    public AnomalyReceipt toRepair(
            @PathVariable UUID id,
            @RequestHeader(value = "Idempotency-Key", required = false) UUID key,
            @Valid @RequestBody AnomalyHandling request) {
        return commands.handle(key, id, "to-repair", request);
    }

    @PostMapping("/{id}/actions/onsite-fixed")
    @PreAuthorize("hasAuthority('inspection:anomaly:handle')")
    @Operation(operationId = "inspection_anomaly_onsite_fixed", summary = "凭处理说明和照片关闭")
    public AnomalyReceipt onsiteFixed(
            @PathVariable UUID id,
            @RequestHeader(value = "Idempotency-Key", required = false) UUID key,
            @Valid @RequestBody AnomalyHandling request) {
        return commands.handle(key, id, "onsite-fixed", request);
    }

    @PostMapping("/{id}/actions/observe")
    @PreAuthorize("hasAuthority('inspection:anomaly:handle')")
    @Operation(operationId = "inspection_anomaly_observe", summary = "登记复查期限并列入观察")
    public AnomalyReceipt observe(
            @PathVariable UUID id,
            @RequestHeader(value = "Idempotency-Key", required = false) UUID key,
            @Valid @RequestBody AnomalyHandling request) {
        return commands.handle(key, id, "observe", request);
    }

    @PostMapping("/{id}/actions/recheck-ok")
    @PreAuthorize("hasAuthority('inspection:anomaly:handle')")
    @Operation(operationId = "inspection_anomaly_recheck_ok", summary = "确认复查正常并关闭")
    public AnomalyReceipt recheckOk(
            @PathVariable UUID id,
            @RequestHeader(value = "Idempotency-Key", required = false) UUID key,
            @Valid @RequestBody AnomalyHandling request) {
        return commands.handle(key, id, "recheck-ok", request);
    }

    @PostMapping("/{id}/actions/invalidate")
    @PreAuthorize("hasAuthority('inspection:anomaly:handle')")
    @Operation(operationId = "inspection_anomaly_invalidate", summary = "说明误报原因并作废")
    public AnomalyReceipt invalidate(
            @PathVariable UUID id,
            @RequestHeader(value = "Idempotency-Key", required = false) UUID key,
            @Valid @RequestBody AnomalyHandling request) {
        return commands.handle(key, id, "invalidate", request);
    }
}
