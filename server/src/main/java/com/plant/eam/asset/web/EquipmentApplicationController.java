package com.plant.eam.asset.web;

import com.plant.eam.asset.api.EquipmentUpdatedRef;
import com.plant.eam.asset.app.EquipmentApplicationService;
import com.plant.eam.asset.app.EquipmentApplicationService.*;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.JsonNode;

@RestController
@RequestMapping("/api/v1/asset/equipment-applications")
@PreAuthorize("hasAuthority('asset:equipment:edit') and hasAuthority('asset:equipment:view')")
public class EquipmentApplicationController {
    private final EquipmentApplicationService forms;

    public EquipmentApplicationController(EquipmentApplicationService forms) {
        this.forms = forms;
    }

    @GetMapping
    public EquipmentApplications myEquipmentApplications() {
        return forms.mine();
    }

    @GetMapping("/templates/{id}")
    @PreAuthorize(
            "hasAuthority('asset:class:view') and hasAuthority('asset:equipment:edit') and hasAuthority('asset:equipment:view')")
    public EquipmentFormTemplate equipmentFormTemplate(@PathVariable UUID id) {
        return forms.template(id);
    }

    @PostMapping("/actions/preview")
    public EquipmentPreview previewSingleEquipment(
            @Valid @RequestBody SingleEquipmentInput request) {
        return forms.preview(request);
    }

    @PostMapping("/actions/submit")
    public UUID submitSingleEquipment(@Valid @RequestBody SingleEquipmentInput request) {
        return forms.submit(request);
    }

    @PostMapping("/{id}/actions/withdraw")
    @io.swagger.v3.oas.annotations.Operation(
            operationId = "asset_application_withdraw",
            summary = "原申请人撤回未处理的设备申请")
    public EquipmentApplications withdraw(@PathVariable UUID id) {
        forms.withdraw(id);
        return forms.mine();
    }

    @PostMapping("/{id}/actions/apply")
    public EquipmentUpdatedRef applySingleEquipment(
            @PathVariable UUID id, @RequestBody(required = false) JsonNode replacement) {
        if (replacement != null) throw new BizException(CommonErrors.BAD_REQUEST);
        return forms.apply(id);
    }
}
