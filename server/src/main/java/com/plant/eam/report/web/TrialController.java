package com.plant.eam.report.web;

import com.plant.eam.report.api.TrialApi.*;
import com.plant.eam.report.app.TrialService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.time.LocalDate;
import java.util.UUID;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@Tag(name = "report")
@RequestMapping("/api/v1/reports")
public class TrialController {
    private final TrialService service;

    public TrialController(TrialService service) {
        this.service = service;
    }

    @GetMapping("/trial")
    @PreAuthorize("hasAuthority('report:kpi:view')")
    @Operation(operationId = "report_trial", summary = "设备、工单、检验与两率同源试算")
    public Calculation trial(
            @RequestParam LocalDate month,
            @RequestParam(required = false) UUID owner,
            @RequestParam(required = false) UUID unit,
            @RequestParam(required = false) String specialty,
            @RequestParam(required = false) String domain,
            @RequestParam(required = false) UUID equipment) {
        return service.calculate(month, owner, unit, specialty, domain, equipment);
    }

    @PostMapping("/manual-fill")
    @PreAuthorize("hasAuthority('report:manual:fill')")
    @Operation(operationId = "report_fill", summary = "月度仪表数据与两率说明")
    public ManualEntry fill(@Valid @RequestBody ManualInput data) {
        return service.fill(data);
    }
}
