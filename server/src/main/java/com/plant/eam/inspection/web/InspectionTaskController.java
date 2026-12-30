package com.plant.eam.inspection.web;

import static com.plant.eam.inspection.api.PlanModel.*;

import com.plant.eam.common.PageResult;
import com.plant.eam.inspection.app.InspectionTasks;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.LocalDate;
import java.util.UUID;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@Tag(name = "inspection")
@RequestMapping("/api/v1/inspection/tasks")
@PreAuthorize("hasAuthority('inspection:task:view')")
public class InspectionTaskController {
    private final InspectionTasks tasks;

    public InspectionTaskController(InspectionTasks tasks) {
        this.tasks = tasks;
    }

    @GetMapping
    // hardcode-ok: 已发布 inspection_task_list 的 OpenAPI 过滤维度说明。
    @Operation(operationId = "inspection_task_list", summary = "按原班组、岗位、路线、状态和窗口起始日分页监控")
    public PageResult<TaskSummary> list(
            @RequestParam(required = false) UUID planId,
            @RequestParam(required = false) UUID execOrgId,
            @RequestParam(required = false) UUID execPostId,
            @RequestParam(required = false) UUID routeId,
            @RequestParam(required = false) UUID unitId,
            @RequestParam(required = false) InspectionTaskState status,
            @RequestParam(required = false) LocalDate from,
            @RequestParam(required = false) LocalDate to,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return tasks.list(
                planId, execOrgId, execPostId, routeId, unitId, status, from, to, page, size);
    }

    @GetMapping("/{id}")
    @Operation(operationId = "inspection_task_get", summary = "读取任务原版、打卡进度和撤回标记")
    public InspectionTaskView get(@PathVariable UUID id) {
        return tasks.get(id);
    }
}
