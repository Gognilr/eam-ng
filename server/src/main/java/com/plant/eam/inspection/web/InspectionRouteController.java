package com.plant.eam.inspection.web;

import static com.plant.eam.inspection.api.InspectionModel.*;

import com.plant.eam.common.PageResult;
import com.plant.eam.inspection.app.*;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

import jakarta.validation.Valid;

import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.*;

@RestController
@Tag(name = "inspection")
@RequestMapping("/api/v1/inspection")
@PreAuthorize("hasAuthority('inspection:route:edit')")
public class InspectionRouteController {
    private final Checkpoints checkpoints;
    private final InspectionTargets targets;
    private final CheckStandards checks;

    public InspectionRouteController(
            Checkpoints checkpoints, InspectionTargets targets, CheckStandards checks) {
        this.checkpoints = checkpoints;
        this.targets = targets;
        this.checks = checks;
    }

    @GetMapping("/routes/equipments")
    @Operation(operationId = "inspection_route_equipment", summary = "选择路线或对象组实物")
    public PageResult<EquipmentChoice> equipment(
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return checks.equipment(page, size, true);
    }

    @GetMapping("/checkpoints")
    @Operation(operationId = "inspection_checkpoint_list", summary = "分页选择范围内的打卡点")
    public PageResult<CheckpointView> checkpointList(
            @RequestParam(required = false) String q,
            @RequestParam(required = false) Boolean enabled,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return checkpoints.list(false, q, enabled, page, size);
    }

    @GetMapping("/checkpoints/{id}")
    @Operation(operationId = "inspection_checkpoint_get", summary = "读取打卡点和可用动作")
    public CheckpointView checkpointGet(@PathVariable UUID id) {
        return checkpoints.get(id);
    }

    @PostMapping("/checkpoints")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(operationId = "inspection_checkpoint_create", summary = "创建打卡点")
    public CheckpointView checkpointCreate(
            @Valid @RequestBody CheckpointWrite body,
            @RequestHeader(name = "Idempotency-Key", required = false) UUID key) {
        return checkpoints.write(null, body, key);
    }

    @PutMapping("/checkpoints/{id}")
    @Operation(operationId = "inspection_checkpoint_update", summary = "按原版本整体维护打卡点")
    public CheckpointView checkpointUpdate(
            @PathVariable UUID id,
            @Valid @RequestBody CheckpointWrite body,
            @RequestHeader(name = "Idempotency-Key", required = false) UUID key) {
        return checkpoints.write(id, body, key);
    }

    @GetMapping("/routes")
    @Operation(operationId = "inspection_route_list", summary = "分页选择范围内的巡检路线")
    public PageResult<RouteView> routeList(
            @RequestParam(required = false) String q,
            @RequestParam(required = false) Boolean enabled,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return targets.routes(q, enabled, page, size);
    }

    @GetMapping("/routes/{id}")
    @Operation(operationId = "inspection_route_get", summary = "读取巡检路线和可用动作")
    public RouteView routeGet(@PathVariable UUID id) {
        return targets.route(id);
    }

    @PostMapping("/routes")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(operationId = "inspection_route_create", summary = "创建巡检路线")
    public RouteView routeCreate(
            @Valid @RequestBody RouteWrite body,
            @RequestHeader(name = "Idempotency-Key", required = false) UUID key) {
        return targets.writeRoute(null, body, key);
    }

    @PutMapping("/routes/{id}")
    @Operation(operationId = "inspection_route_update", summary = "按原版本整体维护巡检路线")
    public RouteView routeUpdate(
            @PathVariable UUID id,
            @Valid @RequestBody RouteWrite body,
            @RequestHeader(name = "Idempotency-Key", required = false) UUID key) {
        return targets.writeRoute(id, body, key);
    }

    @GetMapping("/obj-groups")
    @Operation(operationId = "inspection_group_list", summary = "分页选择范围内的点检对象组")
    public PageResult<GroupView> groupList(
            @RequestParam(required = false) String q,
            @RequestParam(required = false) Boolean enabled,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return targets.groups(q, enabled, page, size);
    }

    @GetMapping("/obj-groups/{id}")
    @Operation(operationId = "inspection_group_get", summary = "读取点检对象组和可用动作")
    public GroupView groupGet(@PathVariable UUID id) {
        return targets.group(id);
    }

    @PostMapping("/obj-groups")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(operationId = "inspection_group_create", summary = "创建点检对象组")
    public GroupView groupCreate(
            @Valid @RequestBody GroupWrite body,
            @RequestHeader(name = "Idempotency-Key", required = false) UUID key) {
        return targets.writeGroup(null, body, key);
    }

    @PutMapping("/obj-groups/{id}")
    @Operation(operationId = "inspection_group_update", summary = "按原版本整体维护点检对象组")
    public GroupView groupUpdate(
            @PathVariable UUID id,
            @Valid @RequestBody GroupWrite body,
            @RequestHeader(name = "Idempotency-Key", required = false) UUID key) {
        return targets.writeGroup(id, body, key);
    }

    @GetMapping("/routes/{id}/points")
    @Operation(operationId = "inspection_route_points", summary = "按路线版本查看有序打卡点")
    public List<StopView> points(@PathVariable UUID id, @RequestParam int version) {
        return targets.stops(id, version);
    }

    @GetMapping("/routes/{id}/points/{pointId}/equipments")
    @Operation(operationId = "inspection_route_members", summary = "按路线版本读取指定点位的有序实物")
    public List<EquipmentChoice> members(
            @PathVariable UUID id, @PathVariable UUID pointId, @RequestParam int version) {
        return targets.members(id, version, pointId);
    }
}
