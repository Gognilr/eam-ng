package com.plant.eam.asset.web;

import com.plant.eam.asset.api.*;
import com.plant.eam.asset.app.SpecialRegistrationSaveService;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/asset/equipments/{id}/special-reg")
@PreAuthorize("hasAuthority('asset:equipment:edit')")
public class SpecialRegistrationController {
    private final SpecialRegistrationApi registrations;
    private final SpecialRegistrationSaveService saves;

    public SpecialRegistrationController(
            SpecialRegistrationApi registrations, SpecialRegistrationSaveService saves) {
        this.registrations = registrations;
        this.saves = saves;
    }

    @GetMapping
    @Operation(operationId = "asset_equipment_special_reg", summary = "按当前设备READ范围读取原特种设备登记")
    public SpecialRegistrationRef get(@PathVariable UUID id) {
        return registrations.get(id);
    }

    @PutMapping
    @Operation(operationId = "asset_equipment_save_special_reg", summary = "保存特种设备登记（固定字段与动态参数）")
    public SpecialRegistrationRef save(
            @PathVariable UUID id,
            @Valid @RequestBody SpecialRegistrationSaveRequest request) {
        return saves.save(
                id,
                new SpecialRegistrationSaveService.Command(
                        request.getVersion(),
                        request.getAttrVersionId(),
                        request.getRegCertNo(),
                        request.getRegisterCode(),
                        request.getDeviceCode(),
                        request.getInternalNo(),
                        request.getInspectionOrg(),
                        request.getLastInspectionDate(),
                        request.getInspectionConclusion(),
                        request.getInspectionCycleMonths(),
                        request.getNextInspectionDate(),
                        Boolean.TRUE.equals(request.getNextDateManual()),
                        request.getSafetyGrade(),
                        request.getAttrs()));
    }
}
