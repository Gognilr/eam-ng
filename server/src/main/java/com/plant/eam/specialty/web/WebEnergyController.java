package com.plant.eam.specialty.web;

import java.util.*;
import java.time.*;
import java.math.BigDecimal;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import jakarta.validation.Valid;
import com.plant.eam.specialty.app.*;
import com.plant.eam.specialty.api.EnergyApi.*;

@RestController
@Tag(name="energy")
@RequestMapping("/api/v1/specialty/energy")
public class WebEnergyController {
    private final EnergyDesk desk;
    public WebEnergyController(EnergyDesk desk){this.desk=desk;}

    @GetMapping("")
    @Operation(operationId="webEnergyList",summary="专业联系单清单")
    @PreAuthorize("hasAuthority('specialty:energy:view')")
    public List<EnergyView> list(){return desk.list();}

    @GetMapping("/{id}")
    @Operation(operationId="webEnergyDetail",summary="专业联系单详情")
    @PreAuthorize("hasAuthority('specialty:energy:view')")
    public EnergyView detail(@PathVariable UUID id){return desk.detail(id);}

    @PostMapping("")
    @Operation(operationId="webEnergyCreate",summary="专业联系单编制申请")
    @PreAuthorize("hasAuthority('specialty:energy:view')")
    public EnergyView create(@RequestBody EnergyCreate request){return desk.create(request);}
}
