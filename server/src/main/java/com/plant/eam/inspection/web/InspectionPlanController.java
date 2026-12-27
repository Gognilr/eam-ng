package com.plant.eam.inspection.web;

import static com.plant.eam.inspection.api.PlanModel.*;

import com.plant.eam.common.PageResult;
import com.plant.eam.inspection.app.InspectionPlans;
import com.plant.eam.inspection.app.InspectionTargets;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

import jakarta.validation.Valid;

import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.*;

@RestController
@Tag(name = "inspection")
@RequestMapping("/api/v1/inspection/plans")
@PreAuthorize("hasAuthority('inspection:plan:edit')")
public class InspectionPlanController {
    private final InspectionPlans plans;
    private final InspectionTargets targets;

    public InspectionPlanController(InspectionPlans plans, InspectionTargets targets) {
        this.plans = plans;
        this.targets = targets;
    }

    @GetMapping
    @Operation(operationId = "inspection_plan_list", summary = "分页查询日常巡检计划和待排影响")
    public PageResult<PlanView> list(
            @RequestParam(required = false) String q,
            @RequestParam(required = false) UUID unitId,
            @RequestParam(required = false) UUID execOrgId,
            @RequestParam(required = false) UUID execPostId,
            @RequestParam(required = false) Boolean enabled,
            @RequestParam(required = false) Boolean paused,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return plans.list(q, unitId, execOrgId, execPostId, enabled, paused, page, size);
    }

    @GetMapping("/{id}")
    @Operation(operationId = "inspection_plan_get", summary = "查看计划、原目标版本及可用动作")
    public PlanView get(@PathVariable UUID id) {
        return plans.get(id);
    }

    @GetMapping("/shifts")
    @Operation(operationId = "inspection_plan_shifts", summary = "读取属地生效的巡检班次起点")
    public InspectionShifts shifts(@RequestParam UUID ownerOrgId) {
        return plans.shifts(ownerOrgId);
    }

    @GetMapping("/targets")
    @Operation(operationId = "inspection_plan_targets", summary = "选择可见路线或对象组，主备组使用资产位号组目录")
    public PageResult<TargetChoice> targets(
            @RequestParam PlanTarget targetKind,
            @RequestParam(required = false) String q,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return targets.planTargets(targetKind, q, page, size);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(operationId = "inspection_plan_create", summary = "创建日常计划并生成窗口内任务")
    public PlanView create(
            @Valid @RequestBody PlanWrite body,
            @RequestHeader(name = "Idempotency-Key", required = false) UUID key) {
        return plans.write(null, body, key);
    }

    @PutMapping("/{id}")
    @Operation(operationId = "inspection_plan_update", summary = "按原版本修改计划，明确保留或重排未开始任务")
    public PlanView update(
            @PathVariable UUID id,
            @Valid @RequestBody PlanWrite body,
            @RequestHeader(name = "Idempotency-Key", required = false) UUID key) {
        return plans.write(id, body, key);
    }

    @PostMapping("/{id}/actions/pause")
    @Operation(operationId = "inspection_plan_pause", summary = "暂停计划并撤回未开始任务")
    public PlanView pause(
            @PathVariable UUID id,
            @Valid @RequestBody PlanAction body,
            @RequestHeader(name = "Idempotency-Key", required = false) UUID key) {
        return plans.action(id, body, true, key);
    }

    @PostMapping("/{id}/actions/resume")
    @Operation(operationId = "inspection_plan_resume", summary = "解除单计划暂停")
    public PlanView resume(
            @PathVariable UUID id,
            @Valid @RequestBody PlanAction body,
            @RequestHeader(name = "Idempotency-Key", required = false) UUID key) {
        return plans.action(id, body, false, key);
    }

    @PostMapping("/actions/pause-by-unit")
    @Operation(operationId = "inspection_plan_pause_unit", summary = "按装置及全部计划版本暂停")
    public List<PlanView> pauseUnit(
            @Valid @RequestBody UnitPlanAction body,
            @RequestHeader(name = "Idempotency-Key", required = false) UUID key) {
        return plans.byUnit(body, true, key);
    }

    @PostMapping("/actions/resume-by-unit")
    @Operation(operationId = "inspection_plan_resume_unit", summary = "解除装置暂停，保留单独暂停")
    public List<PlanView> resumeUnit(
            @Valid @RequestBody UnitPlanAction body,
            @RequestHeader(name = "Idempotency-Key", required = false) UUID key) {
        return plans.byUnit(body, false, key);
    }
}
