package com.plant.eam.maint.web;

import com.plant.eam.common.PageResult;
import com.plant.eam.maint.app.FailureLibrary;
import com.plant.eam.maint.app.FailureLibrary.CaseHint;
import com.plant.eam.maint.app.RepairDesk;
import com.plant.eam.maint.app.RepairDesk.*;
import com.plant.eam.maint.app.WorkOrderService.WorkCommand;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.time.OffsetDateTime;
import java.util.*;
import org.springframework.http.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@Tag(name = "maint")
@RequestMapping("/mapi/v1/maint/desk")
@PreAuthorize("hasAuthority('maint:wo:view')")
public class FieldRepairController {
    private final RepairDesk desk;

    private final FailureLibrary library;

    public FieldRepairController(RepairDesk desk, FailureLibrary library) {
        this.desk = desk;
        this.library = library;
    }

    @GetMapping("/similar")
    @PreAuthorize(
            "hasAuthority('maint:wo:view') and hasAuthority('maint:wo:create') and hasAuthority('maint:case:view')")
    @Operation(operationId = "maint_field_similar", summary = "按设备与选定现象查获权已发布案例")
    public List<CaseHint> similar(@RequestParam UUID equipmentId, @RequestParam String phenomena) {
        return library.recommend(true, null, equipmentId, null, phenomena);
    }

    @GetMapping("/target")
    @PreAuthorize("hasAuthority('maint:wo:view') and hasAuthority('maint:wo:create')")
    @Operation(operationId = "maint_field_target", summary = "按实物编码或位号核对安装和可用字典")
    public RepairTarget target(
            @RequestParam String code,
            @RequestParam(defaultValue = "false") boolean location,
            @RequestParam(required = false) OffsetDateTime occurredAt) {
        return desk.target(true, code, location, occurredAt);
    }

    @GetMapping
    @Operation(operationId = "maint_field_list", summary = "按当前范围查本人或可见工单")
    public PageResult<DeskRow> list(
            @RequestParam(defaultValue = "true") boolean mine,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return desk.list(true, mine, status, keyword, page, size);
    }

    @GetMapping("/{id}/photos/{fileId}")
    @Operation(operationId = "maint_field_photo", summary = "核对本单报修照片并返回缩略图")
    public ResponseEntity<ReportImage> photo(@PathVariable UUID id, @PathVariable UUID fileId) {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(desk.image(true, id, fileId));
    }

    @PostMapping
    @PreAuthorize("hasAuthority('maint:wo:view') and hasAuthority('maint:wo:create')")
    @Operation(operationId = "maint_field_draft", summary = "保存报修草稿，同号同内容可回读原回执")
    public DeskReceipt create(
            @RequestHeader("Idempotency-Key") UUID key, @Valid @RequestBody DraftWrite draft) {
        return desk.write(true, key, null, "create", draft, null);
    }

    @GetMapping("/{id}")
    @Operation(operationId = "maint_field_get", summary = "按当前授权回读原件、版本和可办动作")
    public FieldOrder get(@PathVariable UUID id) {
        return desk.field(id);
    }

    @PostMapping("/{id}/actions/{action}")
    @Operation(operationId = "maint_field_act", summary = "受控终端在线提交、接单和拒单")
    public DeskReceipt act(
            @RequestHeader("Idempotency-Key") UUID key,
            @PathVariable UUID id,
            @PathVariable String action,
            @Valid @RequestBody FieldAction input) {
        return desk.write(
                true,
                key,
                id,
                action,
                null,
                new WorkCommand(
                        input.version(), input.reason(), null, null, null, null, null, null, null));
    }
}
