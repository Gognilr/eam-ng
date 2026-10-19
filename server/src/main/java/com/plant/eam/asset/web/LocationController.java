package com.plant.eam.asset.web;

import com.plant.eam.asset.api.LocationCreateRequest;
import com.plant.eam.asset.api.LocationOwnerHistory;
import com.plant.eam.asset.api.LocationOwnerResult;
import com.plant.eam.asset.api.LocationRef;
import com.plant.eam.asset.api.LocationUpdateRequest;
import com.plant.eam.asset.app.LocationCommandFacade;
import com.plant.eam.asset.app.LocationQueryService;
import com.plant.eam.common.PageResult;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.net.URI;
import java.util.List;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/asset/locations")
public class LocationController {
    private final LocationQueryService query;

    private final LocationCommandFacade commands;

    public LocationController(
            LocationQueryService query,
            @org.springframework.beans.factory.annotation.Qualifier("locationCommandFacade")
                    LocationCommandFacade commands) {
        this.query = query;
        this.commands = commands;
    }

    @GetMapping("/tree")
    @PreAuthorize("hasAuthority('asset:location:view')")
    @Operation(summary = "按父位置懒加载当前范围内位置")
    public List<LocationRef> tree(@RequestParam(required = false) UUID parentId) {
        return query.tree(parentId);
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAuthority('asset:location:view')")
    @Operation(summary = "读取位置与当前可用动作")
    public LocationRef get(@PathVariable UUID id) {
        return query.get(id);
    }

    @GetMapping("/{id}/owner-history")
    @PreAuthorize("hasAuthority('asset:location:view')")
    @Operation(summary = "分页读取位置属地历史")
    public PageResult<LocationOwnerHistory> history(
            @PathVariable UUID id,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return query.history(id, page, size);
    }

    @PostMapping("/{id}/actions/set-owner")
    @PreAuthorize("hasAuthority('asset:location:owner') and hasAuthority('asset:location:view')")
    @Operation(summary = "设置位置属地并重算继承后代")
    public LocationOwnerResult setOwner(
            @PathVariable UUID id, @Valid @RequestBody SetOwnerRequest request) {
        return commands.setOwner(id, request.version(), request.ownerOrgId(), request.reason());
    }

    public record SetOwnerRequest(
            @NotNull @Min(0) Integer version,
            UUID ownerOrgId,
            @NotBlank @Size(max = 300) String reason) {}

    @PostMapping
    @ResponseStatus(org.springframework.http.HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('asset:location:edit') and hasAuthority('asset:location:view')")
    @Operation(summary = "新建位置并计算生效属地与装置")
    public ResponseEntity<LocationRef> create(@Valid @RequestBody LocationCreateRequest request) {
        var result = commands.create(request);
        UUID id = result.id();
        return ResponseEntity.created(URI.create("/api/v1/asset/locations/" + id)).body(result);
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasAuthority('asset:location:edit') and hasAuthority('asset:location:view')")
    @Operation(summary = "维护位置，父级和属地仅通过动作修改")
    public LocationRef update(
            @PathVariable UUID id, @Valid @RequestBody LocationUpdateRequest request) {
        return commands.update(id, request);
    }

    @PostMapping("/{id}/actions/move")
    @PreAuthorize("hasAuthority('asset:location:edit') and hasAuthority('asset:location:view')")
    @Operation(summary = "移动位置并原子重算完整子树")
    public LocationRef move(@PathVariable UUID id, @Valid @RequestBody MoveRequest request) {
        return commands.move(id, request.version(), request.parentId(), request.reason());
    }

    @PostMapping("/{id}/actions/disable")
    @PreAuthorize("hasAuthority('asset:location:edit') and hasAuthority('asset:location:view')")
    @Operation(summary = "通过可信占用检查后停用位置，不级联删除")
    public LocationRef disable(@PathVariable UUID id, @Valid @RequestBody StateRequest request) {
        return commands.status(id, request.version(), false, request.reason());
    }

    @PostMapping("/{id}/actions/enable")
    @PreAuthorize("hasAuthority('asset:location:edit') and hasAuthority('asset:location:view')")
    @Operation(summary = "启用位置，父级与位号约束仍生效")
    public LocationRef enable(@PathVariable UUID id, @Valid @RequestBody StateRequest request) {
        return commands.status(id, request.version(), true, request.reason());
    }

    public record MoveRequest(
            @NotNull @Min(0) Integer version,
            UUID parentId,
            @NotBlank @Size(max = 300) String reason) {}

    public record StateRequest(
            @NotNull @Min(0) Integer version, @NotBlank @Size(max = 300) String reason) {}
}
