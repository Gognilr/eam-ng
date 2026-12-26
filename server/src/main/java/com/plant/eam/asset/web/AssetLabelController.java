package com.plant.eam.asset.web;

import com.plant.eam.print.api.LabelJobApi;
import com.plant.eam.print.api.LabelPdfRenderer.Paper;
import com.plant.eam.print.api.LabelPdfRenderer.Template;
import com.plant.eam.print.api.PrintJobView;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
class AssetLabelController {
    private final LabelJobApi jobs;

    AssetLabelController(LabelJobApi jobs) {
        this.jobs = jobs;
    }

    @PostMapping("/api/v1/asset/labels")
    @PreAuthorize("hasAuthority('asset:label:print')")
    @ResponseStatus(HttpStatus.ACCEPTED)
    @Operation(operationId = "asset_label_create", summary = "按选择顺序异步生成同类设备或位置标签 PDF")
    PrintJobView create(@Valid @RequestBody AssetLabelRequest request) {
        return jobs.createLabels(request.template(), request.paper(), request.docIds());
    }

    record AssetLabelRequest(
            @NotNull @Schema(description = "设备本体或位置标签的发布模板") Template template,
            @NotNull @Schema(description = "须与发布模板纸型一致") Paper paper,
            @NotEmpty @Schema(description = "同类设备或位置编号，按打印顺序排列，不可重复") List<@NotNull UUID> docIds) {}
}
