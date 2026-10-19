package com.plant.eam.asset.web;

import com.plant.eam.asset.api.*;
import io.swagger.v3.oas.annotations.Operation;
import java.util.UUID;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/asset/equipments/{id}/special-reg")
@PreAuthorize("hasAuthority('asset:equipment:edit')")
public class SpecialRegistrationController {
    private final SpecialRegistrationApi registrations;

    public SpecialRegistrationController(SpecialRegistrationApi registrations) {
        this.registrations = registrations;
    }

    @GetMapping
    @Operation(operationId = "asset_equipment_special_reg", summary = "按当前设备READ范围读取原特种设备登记")
    public SpecialRegistrationRef get(@PathVariable UUID id) {
        return registrations.get(id);
    }
}
