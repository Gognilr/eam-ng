package com.plant.eam.inspection.web;

import static com.plant.eam.inspection.api.InspectionModel.*;

import com.plant.eam.common.PageResult;
import com.plant.eam.inspection.app.*;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

import jakarta.validation.Valid;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.*;

@RestController
@Tag(name = "inspection")
@RequestMapping("/mapi/v1/inspection/checkpoints")
@PreAuthorize("hasAuthority('inspection:nfc:bind')")
public class InspectionTagController {
    private final Checkpoints checkpoints;

    public InspectionTagController(Checkpoints checkpoints) {
        this.checkpoints = checkpoints;
    }

    @GetMapping
    @Operation(operationId = "inspection_nfc_list", summary = "受控终端选择可管理的打卡点")
    public PageResult<CheckpointView> list(
            @RequestParam(required = false) String q,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return checkpoints.list(true, q, true, page, size);
    }

    @PostMapping("/{id}/bind-nfc")
    @Operation(operationId = "inspection_nfc_bind", summary = "在线管理员绑定受控终端所读标签")
    public TagBound bind(@PathVariable UUID id, @Valid @RequestBody BindTagRequest body) {
        return checkpoints.bind(id, body);
    }
}
