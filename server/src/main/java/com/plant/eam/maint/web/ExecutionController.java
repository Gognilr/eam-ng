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
@RequestMapping("/api/v1/maint/execution")
@PreAuthorize("hasAuthority('maint:wo:view')")
public class ExecutionController {
    private final ExecutionDesk desk;

    public ExecutionController(ExecutionDesk desk) {
        this.desk = desk;
    }

    @GetMapping("/{id}")
    @Operation(operationId = "maint_execution_view", summary = "按工单查询执行、用料、验收与履历")
    public ExecutionView view(@PathVariable UUID id) {
        return desk.view(false, id);
    }

    @PostMapping("/{id}/actions/{action}")
    @Operation(operationId = "maint_execution_write", summary = "办理本轮维修动作并返回原号回执")
    public DeskReceipt write(
            @PathVariable UUID id,
            @PathVariable String action,
            @RequestHeader("Idempotency-Key") UUID key,
            @RequestBody @Valid ExecutionInput input) {
        return desk.write(false, id, key, action, input, null);
    }

    public record AcceptanceSignature(
            @jakarta.validation.constraints.NotNull @Valid ExecutionInput input,
            @jakarta.validation.constraints.NotBlank String password) {
        @Override
        public String toString() {
            return "验收身份凭据已隐藏";
        }
    }

    @PostMapping("/{id}/actions/sign-accept")
    @Operation(operationId = "maint_execution_sign", summary = "核本人身份和已留签名样，签认本级合格结论")
    public DeskReceipt sign(
            @PathVariable UUID id,
            @RequestHeader("Idempotency-Key") UUID key,
            @RequestBody @Valid AcceptanceSignature request) {
        return desk.write(false, id, key, "sign-accept", request.input(), request.password());
    }
}
