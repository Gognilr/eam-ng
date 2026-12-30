package com.plant.eam.inspection.web;

import static com.plant.eam.inspection.api.ExecutionModel.*;

import com.plant.eam.common.PageResult;
import com.plant.eam.inspection.app.InspectionExecution;
import com.plant.eam.inspection.app.InspectionRecords;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.OffsetDateTime;
import java.util.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@Tag(name = "inspection")
public class InspectionExecutionController {
    private final InspectionExecution execution;
    private final InspectionRecords records;

    public InspectionExecutionController(InspectionExecution execution, InspectionRecords records) {
        this.execution = execution;
        this.records = records;
    }

    @GetMapping("/mapi/v1/inspection/tasks/{id}/execution")
    @PreAuthorize("hasAuthority('inspection:task:execute')")
    @Operation(operationId = "inspection_field_task", summary = "读取本人本机可执行的点、适用项、上次值及动作")
    public FieldTask field(@PathVariable UUID id) {
        return execution.fieldTask(id);
    }

    @GetMapping("/api/v1/inspection/tasks/{id}/execution")
    @PreAuthorize("hasAuthority('inspection:task:view') and hasAuthority('inspection:record:view')")
    @Operation(operationId = "inspection_task_execution", summary = "查看打卡、照片、设备状态、漏检原判和补交")
    public ExecutionHistory history(@PathVariable UUID id) {
        return records.history(id);
    }

    @GetMapping("/api/v1/inspection/tasks/statistics")
    @PreAuthorize("hasAuthority('inspection:task:view')")
    // hardcode-ok: 已发布 inspection_task_statistics 的 OpenAPI 统计维度说明。
    @Operation(operationId = "inspection_task_statistics", summary = "按原窗口起点统计班组、岗位、路线或主要执行人，起含止不含")
    public InspectionStatistics statistics(
            @RequestParam OffsetDateTime from,
            @RequestParam OffsetDateTime to,
            @RequestParam(required = false) UUID execOrgId,
            @RequestParam(required = false) UUID execPostId,
            @RequestParam(required = false) UUID routeId,
            @RequestParam(required = false) UUID executorId,
            @RequestParam(required = false) UUID planId,
            @RequestParam(required = false) UUID unitId,
            @RequestParam(required = false) String status) {
        return records.statistics(
                from, to, execOrgId, execPostId, routeId, executorId, planId, unitId, status);
    }

    @GetMapping("/api/v1/inspection/records")
    @PreAuthorize("hasAuthority('inspection:record:view')")
    @Operation(operationId = "inspection_record_list", summary = "按原任务或现场时间段分页查询检查项与测点，起含止不含")
    public PageResult<InspectionReading> list(
            @RequestParam(required = false) UUID taskId,
            @RequestParam(required = false) UUID equipmentId,
            @RequestParam(required = false) UUID checkItemId,
            @RequestParam(required = false) String itemCode,
            @RequestParam(required = false) String pointCode,
            @RequestParam(required = false) OffsetDateTime from,
            @RequestParam(required = false) OffsetDateTime to,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return records.records(
                taskId, equipmentId, checkItemId, itemCode, pointCode, from, to, page, size);
    }

    @GetMapping("/api/v1/inspection/records/{id}")
    @PreAuthorize("hasAuthority('inspection:record:view')")
    @Operation(operationId = "inspection_record_get", summary = "按终端记录编号回读原始发现")
    public InspectionReading get(@PathVariable UUID id) {
        return records.reading(id);
    }

    @GetMapping("/api/v1/inspection/series")
    @PreAuthorize("hasAuthority('inspection:record:view')")
    @Operation(operationId = "inspection_series", summary = "指定实物、检查项和单测点的测量序列，起含止不含")
    public List<MeasureSeriesPoint> series(
            @RequestParam UUID equipmentId,
            @RequestParam String itemCode,
            @RequestParam(required = false) String pointCode,
            @RequestParam OffsetDateTime from,
            @RequestParam OffsetDateTime to) {
        return records.series(equipmentId, itemCode, pointCode, from, to);
    }

    @GetMapping("/api/v1/inspection/penalties")
    @PreAuthorize("hasAuthority('inspection:penalty:view')")
    @Operation(operationId = "inspection_penalties", summary = "按原任务或月份回查配置产生的扣分")
    public PageResult<InspectionPenalty> penalties(
            @RequestParam(required = false) UUID taskId,
            @RequestParam(required = false) String period,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return records.penalties(taskId, period, page, size);
    }
}
