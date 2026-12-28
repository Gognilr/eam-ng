package com.plant.eam.config.web;

import com.plant.eam.config.app.ConfigPackageService;
import io.swagger.v3.oas.annotations.Operation;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/config/packages")
public class ConfigPackageController {

    private final ConfigPackageService configPackageService;

    public ConfigPackageController(ConfigPackageService configPackageService) {
        this.configPackageService = configPackageService;
    }

    @PostMapping("/export")
    @PreAuthorize("hasAuthority('sys:package:export')")
    @Operation(operationId = "config_package_export", summary = "异步导出选中的配置部分")
    public Callable<ConfigPackageService.ExportResult> export(
            @RequestBody(required = false) PackageExportRequest request) {
        Map<String, List<String>> selectedItems =
                request == null || request.selectedItems() == null
                        ? Map.of()
                        : request.selectedItems();
        return () -> configPackageService.export(selectedItems);
    }

    @PostMapping("/asset-defaults/preview")
    @PreAuthorize("hasAuthority('sys:package:import')")
    @Operation(operationId = "config_assetDefaults_preview", summary = "按本机版本预览新厂建库配置，规则与审批只建草稿")
    public ConfigPackageService.PreviewResult defaults() {
        return configPackageService.previewDefaults();
    }

    @PostMapping("/preview")
    @PreAuthorize("hasAuthority('sys:package:import')")
    @Operation(operationId = "config_package_preview", summary = "校验配置包并预览差异")
    public ConfigPackageService.PreviewResult preview(@RequestBody PackagePreviewRequest request) {
        return configPackageService.preview(request.fileId());
    }

    @PostMapping("/{id}/actions/apply")
    @PreAuthorize("hasAuthority('sys:package:import')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(operationId = "config_package_apply", summary = "应用预览中的所选配置项")
    public void apply(@PathVariable UUID id, @RequestBody PackageApplyRequest request) {
        configPackageService.apply(id, request.selectedItems());
    }

    public record PackageExportRequest(Map<String, List<String>> selectedItems) {}

    public record PackagePreviewRequest(UUID fileId) {}

    public record PackageApplyRequest(Map<String, List<String>> selectedItems) {}
}
