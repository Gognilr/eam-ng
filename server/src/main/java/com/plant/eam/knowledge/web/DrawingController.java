package com.plant.eam.knowledge.web;

import com.plant.eam.knowledge.app.*;
import com.plant.eam.knowledge.app.Drawings.*;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.time.*;
import java.util.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@Tag(name = "drawing")
@RequestMapping("/api/v1/knowledge/drawings")
public class DrawingController {

    private final Drawings work;

    public DrawingController(Drawings work) {
        this.work = work;
    }

    @GetMapping("/by-object")
    @PreAuthorize("hasAuthority('knowledge:drawing:view')")
    @Operation(operationId = "drawing_list", summary = "按实物及位置反查图纸与版本")
    public List<DrawingEdition> list(
            @RequestParam(required = false) UUID equipmentId,
            @RequestParam(required = false) UUID locationId) {
        return work.list(equipmentId, locationId);
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAuthority('knowledge:drawing:view')")
    @Operation(operationId = "drawing_read", summary = "回读图纸原版")
    public DrawingEdition get(@PathVariable UUID id) {
        return work.get(id);
    }

    @PostMapping
    @PreAuthorize("hasAuthority('knowledge:drawing:edit')")
    @Operation(operationId = "drawing_create", summary = "登记图纸版本")
    public DrawingEdition save(@Valid @RequestBody NewDrawing input) {
        return work.save(input);
    }

    @PostMapping("/{id}/actions/{action}")
    @PreAuthorize("hasAuthority('knowledge:drawing:edit')")
    @Operation(operationId = "drawing_step", summary = "补传人工 PDF 或提交本版审批")
    public DrawingEdition step(
            @PathVariable UUID id, @PathVariable String action, @RequestBody DrawingStep step) {
        return work.action(id, action, step);
    }
}
