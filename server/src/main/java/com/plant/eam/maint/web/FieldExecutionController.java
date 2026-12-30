package com.plant.eam.maint.web;

import com.plant.eam.maint.app.ExecutionDesk;
import com.plant.eam.maint.app.ExecutionDesk.*;
import com.plant.eam.maint.app.RepairDesk.DeskReceipt;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@Tag(name = "maint")
@RequestMapping("/mapi/v1/maint/execution")
@PreAuthorize("hasAuthority('maint:wo:view')")
public class FieldExecutionController {
    private final ExecutionDesk desk;

    public FieldExecutionController(ExecutionDesk desk) {
        this.desk = desk;
    }

    @GetMapping("/{id}")
    @Operation(operationId = "maint_field_execution_view", summary = "按工单查询执行、用料、验收与履历")
    public ExecutionView view(@PathVariable UUID id) {
        return desk.view(true, id);
    }

    @PostMapping("/{id}/actions/{action}")
    @Operation(operationId = "maint_field_execution_write", summary = "办理本轮维修动作并返回原号回执")
    public DeskReceipt write(
            @PathVariable UUID id,
            @PathVariable String action,
            @RequestHeader("Idempotency-Key") UUID key,
            @RequestBody @Valid ExecutionInput input) {
        return desk.write(true, id, key, action, input, null);
    }
}
