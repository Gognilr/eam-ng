package com.plant.eam.project.web;

import com.plant.eam.project.api.Turnaround.*;
import com.plant.eam.project.app.TurnaroundDesk;
import io.swagger.v3.oas.annotations.Operation;
import java.util.UUID;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@PreAuthorize("hasAuthority('project:project:view')")
public class TurnaroundController {
    static final String PATH = "/api/v1/project/projects/{id}/turnaround";
    private final TurnaroundDesk desk;

    public TurnaroundController(TurnaroundDesk desk) {
        this.desk = desk;
    }

    @GetMapping(PATH)
    @Operation(operationId = "project_turnaround", summary = "大修调度、验收和移交原件")
    public TurnaroundBoard board(@PathVariable UUID id) {
        return desk.board(id);
    }

    @PostMapping(PATH + "/actions/{action}")
    @Operation(operationId = "project_turnaroundAct", summary = "办理范围、网络、检查与移交")
    public TurnaroundBoard act(
            @PathVariable UUID id,
            @PathVariable String action,
            @RequestHeader("Idempotency-Key") UUID key,
            @RequestBody Input input,
            @RequestHeader(value = "X-Reauth", required = false) String credential) {
        return desk.act(id, action, key, input, credential);
    }

    @GetMapping(
            value = PATH + "/spare-demand",
            produces = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")
    @Operation(operationId = "project_turnaroundDemand", summary = "导出已纳入待办的备件需求")
    public byte[] demand(@PathVariable UUID id) throws java.io.IOException {
        return desk.demand(id);
    }
}
