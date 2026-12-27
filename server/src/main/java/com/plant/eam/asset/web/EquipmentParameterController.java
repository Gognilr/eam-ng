package com.plant.eam.asset.web;

import com.plant.eam.asset.api.EquipmentParameterView;
import com.plant.eam.asset.app.EquipmentParameterQueryService;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.servlet.http.HttpServletRequest;
import java.util.UUID;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/asset/equipments")
public class EquipmentParameterController {
    private final EquipmentParameterQueryService parameters;

    public EquipmentParameterController(EquipmentParameterQueryService parameters) {
        this.parameters = parameters;
    }

    @GetMapping("/{id}/parameters")
    @PreAuthorize("hasAuthority('asset:equipment:view')")
    @Operation(operationId = "asset_equipment_parameters", summary = "按设备自身原版本读取技术参数与获准的引用名称")
    public EquipmentParameterView get(@PathVariable UUID id, HttpServletRequest request) {
        if (!request.getParameterMap().isEmpty()) throw new BizException(CommonErrors.BAD_REQUEST);
        return parameters.get(id);
    }
}
