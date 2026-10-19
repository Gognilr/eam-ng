package com.plant.eam.asset.web;

import com.plant.eam.asset.api.PositionGroupRef;
import com.plant.eam.asset.api.PositionGroupRequest;
import com.plant.eam.asset.app.LocationCommandFacade;
import com.plant.eam.asset.app.LocationMaintenanceService;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.Valid;
import java.net.URI;
import java.util.List;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/asset/position-groups")
public class PositionGroupController {
    private final LocationMaintenanceService service;
    private final LocationCommandFacade commands;

    public PositionGroupController(
            LocationMaintenanceService service,
            @org.springframework.beans.factory.annotation.Qualifier("locationCommandFacade")
                    LocationCommandFacade commands) {
        this.commands = commands;
        this.service = service;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('asset:location:view')")
    @Operation(summary = "读取范围内主备位号组")
    public List<PositionGroupRef> list() {
        return service.groups();
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAuthority('asset:location:view')")
    @Operation(summary = "读取主备位号组")
    public PositionGroupRef get(@PathVariable UUID id) {
        return service.group(id);
    }

    @PostMapping
    @ResponseStatus(org.springframework.http.HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('asset:location:edit') and hasAuthority('asset:location:view')")
    @Operation(summary = "新建主备位号组，省略并行数使用数据库默认")
    public ResponseEntity<PositionGroupRef> create(
            @Valid @RequestBody PositionGroupRequest request) {
        var result = commands.createGroup(request);
        UUID id = result.id();
        return ResponseEntity.created(URI.create("/api/v1/asset/position-groups/" + id))
                .body(result);
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasAuthority('asset:location:edit') and hasAuthority('asset:location:view')")
    @Operation(summary = "维护主备位号组，校验已有成员的范围和装置")
    public PositionGroupRef update(
            @PathVariable UUID id, @Valid @RequestBody PositionGroupRequest request) {
        return commands.updateGroup(id, request);
    }
}
