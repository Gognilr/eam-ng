package com.plant.eam.hazard.web;

import com.plant.eam.hazard.api.HazardModel.*;
import com.plant.eam.hazard.api.PreventionModel.*;
import com.plant.eam.hazard.app.*;
import com.plant.eam.inspection.api.ExecutionModel.InspectionReading;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@Tag(name = "hazard")
public class GovernanceController {
    private final GovernanceDesk desk;
    private final HazardAdministration admin;
    private final PreventionLedger ledger;
    private final RiskDesk risk;

    GovernanceController(
            GovernanceDesk desk,
            HazardAdministration admin,
            PreventionLedger ledger,
            RiskDesk risk) {
        this.desk = desk;
        this.admin = admin;
        this.ledger = ledger;
        this.risk = risk;
    }

    public record HazardActionInput(@NotNull @Valid Governance data, String credential)
            implements Strict {
        @Override
        public String toString() {
            return "隐患办理（凭证隐藏）";
        }
    }

    public record HazardFieldInput(
            @NotNull Integer version,
            @Size(max = 2000) String note,
            @NotNull List<@NotNull @Valid HazardPhoto> files,
            String credential)
            implements Strict {
        @Override
        public String toString() {
            return "现场办理（凭证隐藏）";
        }
    }

    @GetMapping("/api/v1/hazard/tools")
    @PreAuthorize("hasAuthority('hazard:hazard:view') or hasAuthority('hazard:hazard:report')")
    @Operation(operationId = "hazard_tools", summary = "本人积分、治理选项与外部检查")
    public HazardTools tools() {
        return admin.tools(false);
    }

    @GetMapping("/api/v1/hazard/hazards/{id}")
    @PreAuthorize("hasAuthority('hazard:hazard:view')")
    @Operation(operationId = "hazard_history", summary = "隐患治理记录和对账")
    public HazardHistory history(@PathVariable UUID id) {
        return desk.history(false, id);
    }

    @PostMapping("/api/v1/hazard/governance/{id}/actions/{action}")
    @PreAuthorize("hasAuthority('hazard:hazard:view')")
    @Operation(operationId = "hazard_govern", summary = "办理隐患并保留原号")
    public HazardReceipt govern(
            @PathVariable UUID id,
            @PathVariable String action,
            @RequestHeader("Idempotency-Key") UUID key,
            @Valid @RequestBody HazardActionInput body) {
        return desk.govern(false, id, action, key, body.data(), body.credential());
    }

    @GetMapping("/mapi/v1/hazard/hazards/{id}/photos/{fileId}")
    @PreAuthorize("hasAuthority('hazard:hazard:view')")
    @Operation(operationId = "hazard_mphoto", summary = "在当前范围核对整改前后照片")
    public org.springframework.http.ResponseEntity<
                    com.plant.eam.inspection.api.AnomalyModel.AnomalyThumbnail>
            mphoto(@PathVariable UUID id, @PathVariable UUID fileId) {
        return org.springframework.http.ResponseEntity.ok()
                .cacheControl(org.springframework.http.CacheControl.noStore())
                .body(desk.photo(id, fileId));
    }

    @GetMapping("/mapi/v1/hazard/tools")
    @PreAuthorize("hasAuthority('hazard:hazard:view') or hasAuthority('hazard:hazard:report')")
    @Operation(operationId = "hazard_mtools", summary = "本人积分、治理选项与外部检查")
    public HazardTools mtools() {
        return admin.tools(true);
    }

    @GetMapping("/mapi/v1/hazard/hazards/{id}")
    @PreAuthorize("hasAuthority('hazard:hazard:view')")
    @Operation(operationId = "hazard_mhistory", summary = "隐患治理记录和对账")
    public HazardHistory mhistory(@PathVariable UUID id) {
        return desk.history(true, id);
    }

    @PostMapping("/mapi/v1/hazard/governance/{id}/actions/{action}")
    @PreAuthorize("hasAuthority('hazard:hazard:view')")
    @Operation(operationId = "hazard_mgovern", summary = "办理隐患并保留原号")
    public HazardReceipt mgovern(
            @PathVariable UUID id,
            @PathVariable String action,
            @RequestHeader("Idempotency-Key") UUID key,
            @Valid @RequestBody HazardFieldInput body) {
        return desk.govern(
                true,
                id,
                action,
                key,
                new Governance(
                        body.version(),
                        body.note(),
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        body.files(),
                        null),
                body.credential());
    }

    @PostMapping("/api/v1/hazard/major-criteria")
    @PreAuthorize("hasAuthority('hazard:config:edit')")
    @Operation(operationId = "hazard_criterion", summary = "按版本维护重大判定依据")
    public UUID criterion(
            @RequestHeader("Idempotency-Key") UUID key, @Valid @RequestBody Criterion body) {
        return admin.criterion(key, body);
    }

    @PostMapping("/api/v1/hazard/ext-inspections")
    @PreAuthorize("hasAuthority('hazard:ext:edit')")
    @Operation(operationId = "hazard_visit", summary = "登记外部检查")
    public VisitView visit(
            @RequestHeader("Idempotency-Key") UUID key, @Valid @RequestBody CheckVisit body) {
        return admin.create(key, body);
    }

    @PostMapping("/api/v1/hazard/ext-inspections/{id}/issues")
    @PreAuthorize("hasAuthority('hazard:ext:edit')")
    @Operation(operationId = "hazard_issue", summary = "登记检查问题")
    public HazardReceipt issue(
            @PathVariable UUID id,
            @RequestHeader("Idempotency-Key") UUID key,
            @Valid @RequestBody ExternalIssue body) {
        return admin.issue(id, key, body);
    }

    @PostMapping("/api/v1/hazard/ext-inspections/{id}/actions/{action}")
    @PreAuthorize("hasAuthority('hazard:ext:edit')")
    @Operation(operationId = "hazard_handleVisit", summary = "开始整改、生成反馈或关闭")
    public VisitView handleVisit(
            @PathVariable UUID id,
            @PathVariable String action,
            @RequestHeader("Idempotency-Key") UUID key,
            @RequestParam int version) {
        return admin.action(id, key, action, version);
    }

    @GetMapping("/api/v1/hazard/ext-inspections/{id}/feedback")
    @PreAuthorize("hasAuthority('hazard:ext:edit')")
    @Operation(operationId = "hazard_feedback", summary = "回读冻结反馈")
    public HazardFeedback feedback(@PathVariable UUID id) {
        return admin.feedback(id);
    }

    @GetMapping("/api/v1/hazard/act/rankings")
    @PreAuthorize("hasAuthority('hazard:act:view')")
    @Operation(operationId = "hazard_rankings", summary = "按周期读取排名")
    public ActSheet rankings(@RequestParam String period) {
        return ledger.ranking(period, false);
    }

    @PostMapping("/api/v1/hazard/act/rankings/actions/generate-ranking")
    @PreAuthorize("hasAuthority('hazard:act:rate')")
    @Operation(operationId = "hazard_rank", summary = "生成已结束期间排名")
    public ActSheet rank(@RequestParam String period) {
        return ledger.ranking(period, true);
    }

    @GetMapping("/api/v1/hazard/risk/objects")
    @PreAuthorize("hasAuthority('hazard:risk:view')")
    @Operation(operationId = "hazard_riskBoard", summary = "读取风险对象、措施和四色图")
    public RiskBoard riskBoard() {
        return risk.board();
    }

    @PostMapping("/api/v1/hazard/risk/methods")
    @PreAuthorize("hasAuthority('hazard:risk:edit')")
    @Operation(operationId = "hazard_method", summary = "维护评价方法")
    public UUID method(
            @RequestHeader("Idempotency-Key") UUID key, @Valid @RequestBody RiskMethod body) {
        return risk.method(key, body);
    }

    @PostMapping("/api/v1/hazard/risk/objects")
    @PreAuthorize("hasAuthority('hazard:risk:edit')")
    @Operation(operationId = "hazard_assess", summary = "按已发布因子计算风险等级")
    public RiskLine assess(
            @RequestHeader("Idempotency-Key") UUID key, @Valid @RequestBody RiskAssessment body) {
        return risk.register(key, body);
    }

    @PostMapping("/api/v1/hazard/risk/measures/{id}/actions/sync-check-plan")
    @PreAuthorize("hasAuthority('hazard:risk:edit')")
    @Operation(operationId = "hazard_schedule", summary = "生成或改排巡检排查计划")
    public RiskLine schedule(
            @PathVariable UUID id,
            @RequestHeader("Idempotency-Key") UUID key,
            @Valid @RequestBody RiskPlan body) {
        return risk.schedule(id, key, body);
    }

    @GetMapping("/api/v1/hazard/risk/check-records")
    @PreAuthorize("hasAuthority('hazard:risk:view')")
    @Operation(operationId = "hazard_checks", summary = "关联排查记录")
    public List<InspectionReading> checks(@RequestParam UUID measureId) {
        return risk.records(measureId);
    }

    @PutMapping("/api/v1/hazard/risk/map")
    @PreAuthorize("hasAuthority('hazard:risk:edit')")
    @Operation(operationId = "hazard_map", summary = "保存四色图及位置区域")
    public HazardMap map(
            @RequestHeader("Idempotency-Key") UUID key, @Valid @RequestBody HazardMap body) {
        return risk.saveMap(key, body);
    }
}
