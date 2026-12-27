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
@PreAuthorize("hasAuthority('inspection:std:edit')")
public class InspectionStandardController {
    private final CheckStandards checks;
    private final StandardPropagation propagation;

    public InspectionStandardController(CheckStandards checks, StandardPropagation propagation) {
        this.checks = checks;
        this.propagation = propagation;
    }

    @GetMapping("/class-items/options")
    @Operation(operationId = "inspection_standard_options", summary = "选择检查方法、单位和异常现象")
    public CheckOptions options() {
        return checks.options();
    }

    @GetMapping("/class-items/equipments")
    @Operation(operationId = "inspection_standard_equipment", summary = "选择可见实物")
    public PageResult<EquipmentChoice> equipment(
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return checks.equipment(page, size, false);
    }

    @GetMapping("/class-items")
    @Operation(operationId = "inspection_classItem_list", summary = "查询子类标准")
    public List<CheckItem> classItemList(@RequestParam UUID classId) {
        return checks.list(classId, true);
    }

    @PostMapping("/class-items")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(operationId = "inspection_classItem_create", summary = "新建子类标准")
    public CheckItem classItemCreate(
            @RequestParam UUID classId,
            @Valid @RequestBody CheckWrite body,
            @RequestHeader(name = "Idempotency-Key", required = false) UUID key) {
        return checks.save(classId, true, null, body, key);
    }

    @PutMapping("/class-items/{id}")
    @Operation(operationId = "inspection_classItem_update", summary = "按版本维护或停用子类标准")
    public CheckItem classItemUpdate(
            @RequestParam UUID classId,
            @PathVariable UUID id,
            @Valid @RequestBody CheckWrite body,
            @RequestHeader(name = "Idempotency-Key", required = false) UUID key) {
        return checks.save(classId, true, id, body, key);
    }

    @GetMapping("/equipments/{equipmentId}/items")
    @Operation(operationId = "inspection_equipmentItem_list", summary = "查询设备检查项和来源版本")
    public List<CheckItem> equipmentItemList(@PathVariable UUID equipmentId) {
        return checks.list(equipmentId, false);
    }

    @PostMapping("/equipments/{equipmentId}/items")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(operationId = "inspection_equipmentItem_create", summary = "新建本机检查项")
    public CheckItem equipmentItemCreate(
            @PathVariable UUID equipmentId,
            @Valid @RequestBody CheckWrite body,
            @RequestHeader(name = "Idempotency-Key", required = false) UUID key) {
        return checks.save(equipmentId, false, null, body, key);
    }

    @PutMapping("/equipments/{equipmentId}/items/{id}")
    @Operation(operationId = "inspection_equipmentItem_update", summary = "按版本维护或停用设备检查项并保留定制")
    public CheckItem equipmentItemUpdate(
            @PathVariable UUID equipmentId,
            @PathVariable UUID id,
            @Valid @RequestBody CheckWrite body,
            @RequestHeader(name = "Idempotency-Key", required = false) UUID key) {
        return checks.save(equipmentId, false, id, body, key);
    }

    @GetMapping("/equipments/{equipmentId}/items/applicable")
    @Operation(
            operationId = "inspection_equipmentItem_applicable",
            summary = "按层次和实际使用状态预览生效检查项与跳过原因")
    public ApplicableItems applicable(@PathVariable UUID equipmentId, @RequestParam Layer layer) {
        return checks.applicable(equipmentId, layer);
    }

    @GetMapping("/equipments/{equipmentId}/items/differences")
    @Operation(operationId = "inspection_equipmentItem_compare", summary = "对比子类、继承项和本机定制")
    public ItemComparison compare(@PathVariable UUID equipmentId) {
        return checks.differences(equipmentId);
    }

    @PostMapping("/class-items/actions/preview")
    @Operation(operationId = "inspection_classItem_preview", summary = "预览一个标准版本影响的设备与跳过原因")
    public PropagationPreview preview(@Valid @RequestBody StandardSelection body) {
        return propagation.preview(body);
    }

    @PostMapping("/class-items/actions/propagate")
    @Operation(operationId = "inspection_classItem_propagate", summary = "确认本人预览并重查范围、来源及版本")
    public PropagationResult propagate(@Valid @RequestBody PropagateRequest body) {
        return propagation.propagate(body);
    }
}
