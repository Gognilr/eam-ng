package com.plant.eam.maint.web;

import com.plant.eam.common.PageResult;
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
@RequestMapping("/api/v1/maint/desk")
@PreAuthorize("hasAuthority('maint:wo:view')")
public class RepairDeskController {
    private final RepairDesk desk;

    public RepairDeskController(RepairDesk desk) {
        this.desk = desk;
    }

    @GetMapping("/target")
    @PreAuthorize("hasAuthority('maint:wo:view') and hasAuthority('maint:wo:create')")
    @Operation(operationId = "maint_desk_target", summary = "按实物编码或位号核对安装和可用字典")
    public RepairTarget target(
            @RequestParam String code,
            @RequestParam(defaultValue = "false") boolean location,
            @RequestParam(required = false) OffsetDateTime occurredAt) {
        return desk.target(false, code, location, occurredAt);
    }

    @GetMapping
    @Operation(operationId = "maint_desk_list", summary = "按当前范围查本人或可见工单")
    public PageResult<DeskRow> list(
            @RequestParam(defaultValue = "true") boolean mine,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return desk.list(false, mine, status, keyword, page, size);
    }

    @GetMapping("/{id}/photos/{fileId}")
    @Operation(operationId = "maint_desk_photo", summary = "核对本单报修照片并返回缩略图")
    public ResponseEntity<ReportImage> photo(@PathVariable UUID id, @PathVariable UUID fileId) {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(desk.image(false, id, fileId));
    }

    @PostMapping
    @PreAuthorize("hasAuthority('maint:wo:view') and hasAuthority('maint:wo:create')")
    @Operation(operationId = "maint_desk_draft", summary = "保存报修草稿，同号同内容可回读原回执")
    public DeskReceipt create(
            @RequestHeader("Idempotency-Key") UUID key, @Valid @RequestBody DraftWrite draft) {
        return desk.write(false, key, null, "create", draft, null);
    }

    @GetMapping("/{id}")
    @Operation(operationId = "maint_desk_get", summary = "按当前授权回读原件、版本和可办动作")
    public DeskDetail get(@PathVariable UUID id) {
        return desk.detail(id);
    }

    @GetMapping("/{id}/materials")
    @PreAuthorize(
            "hasAuthority('maint:wo:view') and hasAuthority('spare:side:view') and hasAuthority('spare:side:manage')")
    @Operation(operationId = "maint_desk_materials", summary = "逐库核对当前授权机旁物料，不推算可领总量")
    public List<DeskMaterial> materials(
            @PathVariable UUID id, @RequestParam(required = false) String keyword) {
        return desk.materials(id, keyword);
    }

    @PostMapping("/{id}/actions/{action}")
    @Operation(operationId = "maint_desk_act", summary = "按原单版本办理，丢回执可用原请求恢复")
    public DeskReceipt act(
            @RequestHeader("Idempotency-Key") UUID key,
            @PathVariable UUID id,
            @PathVariable String action,
            @Valid @RequestBody WorkCommand input) {
        return desk.write(false, key, id, action, null, input);
    }
}
