package com.plant.eam.asset.web;

import com.plant.eam.asset.api.*;
import com.plant.eam.asset.app.FieldRuntime;
import com.plant.eam.asset.app.FieldRuntime.FieldRun;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@Tag(name = "fieldrun")
public class FieldRunController {
    private final FieldRuntime runtime;

    public FieldRunController(FieldRuntime runtime) {
        this.runtime = runtime;
    }

    @GetMapping("/mapi/v1/asset/run-events")
    @PreAuthorize(
            "(hasAuthority('asset:equipment:view') and hasAuthority('asset:run-event:record'))")
    @Operation(operationId = "fieldrun_lookup", summary = "按编码核实实物和启停原件")
    public FieldRun lookup(@RequestParam String code) {
        return runtime.get(code);
    }

    @PostMapping("/mapi/v1/asset/run-events")
    @PreAuthorize(
            "(hasAuthority('asset:equipment:view') and hasAuthority('asset:run-event:record'))")
    @Operation(operationId = "fieldrun_record", summary = "有权受控终端登记启停")
    public RunEventView record(
            @Valid @RequestBody RunEventCreate body, @RequestHeader("Idempotency-Key") UUID key) {
        return runtime.record(key, body);
    }
}
