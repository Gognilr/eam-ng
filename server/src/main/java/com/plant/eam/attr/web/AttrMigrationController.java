package com.plant.eam.attr.web;

import com.plant.eam.attr.api.AttrMigrationAccepted;
import com.plant.eam.attr.api.AttrMigrationPreview;
import com.plant.eam.attr.api.AttrMigrationStatus;
import com.plant.eam.attr.app.AttrMigrationCoordinator;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.ObjectMapper;

@RestController
@RequestMapping("/api/v1/attr/migrations")
public class AttrMigrationController {

    private final AttrMigrationCoordinator coordinator;
    private final ObjectMapper objectMapper;

    public AttrMigrationController(
            AttrMigrationCoordinator coordinator, ObjectMapper objectMapper) {
        this.coordinator = coordinator;
        this.objectMapper = objectMapper;
    }

    @PostMapping
    @PreAuthorize("hasAuthority('sys:attr:publish')")
    @Operation(operationId = "attr_migration_preview", summary = "创建属性迁移并预览")
    public ResponseEntity<AttrMigrationPreview> preview(
            @Valid @RequestBody MigrationCreateRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(
                        coordinator.preview(
                                request.templateId(),
                                request.fromVersionId(),
                                request.toVersionId(),
                                objectMapper.valueToTree(request.mapping())));
    }

    @PostMapping("/{id}/actions/run")
    @PreAuthorize("hasAuthority('sys:attr:publish')")
    @Operation(operationId = "attr_migration_run", summary = "异步执行属性迁移")
    public ResponseEntity<AttrMigrationAccepted> run(@PathVariable UUID id) {
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(coordinator.run(id));
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAuthority('sys:attr:view')")
    @Operation(operationId = "attr_migration_get", summary = "查询属性迁移状态")
    public AttrMigrationStatus migration(@PathVariable UUID id) {
        return coordinator.status(id);
    }

    public record MigrationCreateRequest(
            @NotNull UUID templateId,
            @NotNull UUID fromVersionId,
            @NotNull UUID toVersionId,
            @NotNull Map<String, Object> mapping) {}
}
