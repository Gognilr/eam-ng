package com.plant.eam.maint.web;

import com.plant.eam.common.PageResult;
import com.plant.eam.maint.app.FailureChoices.*;
import com.plant.eam.maint.app.FailureLibrary;
import com.plant.eam.maint.app.FailureLibrary.*;
import com.plant.eam.maint.app.RepairDesk.*;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.Valid;
import java.util.*;
import org.springframework.http.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/maint")
@PreAuthorize("hasAuthority('maint:case:view') and hasAuthority('maint:wo:view')")
public class FailureController {
    private final FailureLibrary library;

    public FailureController(FailureLibrary library) {
        this.library = library;
    }

    @GetMapping("/phenomena")
    @PreAuthorize("hasAuthority('maint:wo:create') or hasAuthority('maint:config:edit')")
    @Operation(operationId = "maint_phenomena", summary = "按子类频率获取有效常见现象")
    public List<DeskOption> phenomena(@RequestParam UUID classId) {
        return library.phenomena(classId);
    }

    @GetMapping("/class-phenomena")
    @PreAuthorize("hasAuthority('maint:config:edit')")
    @Operation(operationId = "maint_phenomena_settings", summary = "当前子类常见现象及部位")
    public FailureSetup setup(@RequestParam UUID classId) {
        return library.setup(classId);
    }

    @PostMapping("/class-phenomena")
    @PreAuthorize("hasAuthority('maint:config:edit')")
    @Operation(operationId = "maint_phenomena_add", summary = "新增子类常见现象")
    public FailureSetup add(@Valid @RequestBody FailureChange change) {
        return library.change(null, change);
    }

    @PutMapping("/class-phenomena/{id}")
    @PreAuthorize("hasAuthority('maint:config:edit')")
    @Operation(operationId = "maint_phenomena_update", summary = "调整子类现象顺序或启停")
    public FailureSetup change(@PathVariable UUID id, @Valid @RequestBody FailureChange change) {
        return library.change(id, change);
    }

    @GetMapping("/work-orders/{id}/failure-choices")
    @PreAuthorize("hasAuthority('maint:wo:view')")
    @Operation(operationId = "maint_failure_choices", summary = "按工单实物查询部位、设备清单和故障字典")
    public List<FailureChoice> choices(@PathVariable UUID id) {
        return library.options(id);
    }

    @GetMapping("/fault-cases")
    @Operation(operationId = "maint_cases", summary = "按原单范围及审编权查询案例")
    public PageResult<CaseRow> list(
            @RequestParam(required = false) UUID orderId,
            @RequestParam(required = false) UUID classId,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "false") boolean typical,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return library.list(orderId, classId, status, keyword, typical, page, size);
    }

    @GetMapping("/fault-cases/recommend")
    @Operation(operationId = "maint_case_recommend", summary = "报修或评估时按子类和原选现象推荐已发布案例")
    public List<CaseHint> recommend(
            @RequestParam(required = false) UUID orderId,
            @RequestParam(required = false) UUID equipmentId,
            @RequestParam(required = false) UUID classId,
            @RequestParam(required = false) String phenomena) {
        return library.recommend(false, orderId, equipmentId, classId, phenomena);
    }

    @GetMapping("/fault-cases/{id}")
    @Operation(operationId = "maint_case_get", summary = "回读原件、审编历史和可办动作")
    public CaseDetail detail(@PathVariable UUID id) {
        return library.get(id);
    }

    @GetMapping("/fault-cases/{id}/photos/{fileId}")
    @Operation(operationId = "maint_case_photo", summary = "按原工单附件授权查验最终完工照片")
    public ResponseEntity<ReportImage> photo(@PathVariable UUID id, @PathVariable UUID fileId) {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(library.image(id, fileId));
    }

    @PostMapping("/fault-cases/{id}/actions/{action}")
    @PreAuthorize(
            "hasAuthority('maint:case:view') and hasAuthority('maint:case:review') and hasAuthority('maint:wo:view')")
    @Operation(operationId = "maint_case_review", summary = "按原单专业审编、发布、归档或设置典型")
    public CaseRow act(
            @PathVariable UUID id,
            @PathVariable String action,
            @Valid @RequestBody CaseEdit input) {
        return library.act(id, action, input);
    }
}
