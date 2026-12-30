package com.plant.eam.pm.web;

import com.plant.eam.pm.api.PmModel.*;
import com.plant.eam.pm.app.*;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/mapi/v1/pm")
@PreAuthorize("isAuthenticated()")
@Transactional
public class MobilePmController {
    private final Lubrication lube;
    private final Procedures procedures;
    private final PmStore s;
    private final Deferrals deferrals;

    public MobilePmController(
            Lubrication lube, Procedures procedures, PmStore s, Deferrals deferrals) {
        this.lube = lube;
        this.procedures = procedures;
        this.s = s;
        this.deferrals = deferrals;
    }

    @GetMapping("/lube-tasks")
    @Tag(name = "inspection")
    @PreAuthorize("hasAuthority('pm:lube:execute')")
    @Operation(operationId = "inspection_lubeTasks", summary = "本机润滑待办")
    public Lubrication.LubeWindow tasks() {
        return lube.tasks();
    }

    @PostMapping("/lube-tasks/{id}/actions/record")
    @Tag(name = "inspection")
    @PreAuthorize("hasAuthority('pm:lube:execute')")
    @Operation(operationId = "inspection_lubeRecord", summary = "复核实物标签并回写实耗")
    public Lubrication.LubeReceipt record(
            @PathVariable UUID id, @Valid @RequestBody LubeInput input) {
        return lube.record(id, input);
    }

    public record PmDelay(UUID id, int version) {}

    @PostMapping("/deferrals")
    @Tag(name = "inspection")
    @PreAuthorize("hasAuthority('pm:deferral:apply') and hasAuthority('pm:lube:execute')")
    @Operation(operationId = "inspection_lubeDelay", summary = "换油延期送审")
    public PmDelay delay(@Valid @RequestBody Deferral input) {
        if (!"DEFER".equals(input.action())
                || input.ids().size() != 1
                || lube.tasks().items().stream()
                        .noneMatch(
                                v ->
                                        input.ids().contains(v.id())
                                                && v.availableActions().contains("defer")))
            throw new com.plant.eam.common.api.BizException(
                    com.plant.eam.common.CommonErrors.NOT_FOUND);
        var row = deferrals.request(input);
        return new PmDelay(row.id(), row.version());
    }

    public record PmOriginal(UUID id, String title, String text) {}

    @GetMapping("/procedures/{id}")
    @Tag(name = "mobileKnowledge")
    @PreAuthorize("hasAuthority('pm:proc:view')")
    @Operation(operationId = "mobileKnowledge_procedure", summary = "在本人终端读取已投递规程版本")
    public PmOriginal original(@PathVariable UUID id) {
        var row = procedures.original(id);
        if (procedures.readable(s.actor(), id).isEmpty())
            throw new com.plant.eam.common.api.BizException(
                    com.plant.eam.common.CommonErrors.NOT_FOUND);
        var doc = s.body(row, Procedure.class);
        var text =
                new StringBuilder()
                        .append(doc.effective())
                        .append(" · ")
                        .append(doc.cycle())
                        .append("\n")
                        .append(Objects.toString(doc.scope(), ""))
                        .append("\n");
        text.append(doc.work().level())
                .append(" · 作业票 ")
                .append(String.join("、", doc.work().permits()))
                .append("\n");
        for (var v : doc.steps())
            text.append(v.section())
                    .append("　")
                    .append(v.text())
                    .append("　")
                    .append(Objects.toString(v.standard(), ""))
                    .append("　")
                    .append(Objects.toString(v.control(), ""))
                    .append(
                            v.measured()
                                    ? " 实测 "
                                            + Objects.toString(v.lower(), "—")
                                            + " 至 "
                                            + Objects.toString(v.upper(), "—")
                                    : "")
                    .append(v.acceptance() ? " · 验收" : "")
                    .append("\n");
        text.append("工时 ").append(doc.work().hours()).append("\n");
        for (var v : doc.work().parts())
            text.append(v.code())
                    .append(" ")
                    .append(v.name())
                    .append(" ")
                    .append(v.quantity())
                    .append(v.unit())
                    .append("\n");
        return new PmOriginal(id, row.title(), text.toString());
    }
}
