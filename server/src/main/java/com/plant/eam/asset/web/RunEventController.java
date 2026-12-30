package com.plant.eam.asset.web;

import com.plant.eam.asset.api.*;
import com.plant.eam.asset.app.RunEventCommands;
import com.plant.eam.asset.app.RuntimeQueries;
import com.plant.eam.common.PageResult;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.time.OffsetDateTime;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/asset")
@Tag(name = "asset")
@PreAuthorize("hasAuthority('asset:equipment:view')")
public class RunEventController {
    private final RuntimeQueries queries;
    private final RunEventCommands commands;

    public RunEventController(RuntimeQueries queries, RunEventCommands commands) {
        this.queries = queries;
        this.commands = commands;
    }

    @GetMapping("/run-events")
    @Operation(operationId = "asset_runEvent_list", summary = "按实物查询启停原件和作废记录")
    public PageResult<RunEventView> list(
            @RequestParam UUID equipmentId,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return queries.list(equipmentId, page, size);
    }

    @PostMapping("/run-events")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('asset:equipment:view') and hasAuthority('asset:run-event:record')")
    @Operation(operationId = "asset_runEvent_record", summary = "登记启停，连续启动须核对并明确上次停止时刻")
    public RunEventView record(
            @Valid @RequestBody RunEventCreate body,
            @RequestHeader(name = "Idempotency-Key", required = false) UUID key) {
        return commands.record(body, key);
    }

    @PostMapping("/run-events/{id}/actions/void")
    @PreAuthorize("hasAuthority('asset:equipment:view') and hasAuthority('asset:run-event:record')")
    @Operation(operationId = "asset_runEvent_void", summary = "按原版本作废并重算实物运行时间")
    public RunEventView voidEvent(
            @PathVariable UUID id,
            @Valid @RequestBody RunEventVoidParams body,
            @RequestHeader(name = "Idempotency-Key", required = false) UUID key) {
        return commands.voidEvent(id, body, key);
    }

    @GetMapping("/runtime")
    @Operation(
            operationId = "asset_runtime_get",
            summary = "按实物查询运行时长、启动次数、日月累计及待核对状态",
            description = "from 含、to 不含，均使用带偏移时刻。日、月按上海时间划分。needsReview 时有缺口，不能作为完整统计。")
    public RuntimeView runtime(
            @RequestParam UUID equipmentId,
            @RequestParam OffsetDateTime from,
            @RequestParam OffsetDateTime to) {
        return queries.statistics(equipmentId, from, to);
    }
}
