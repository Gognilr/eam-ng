package com.plant.eam.imports.web;

import com.plant.eam.imports.api.*;
import com.plant.eam.imports.app.ImportService;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.*;
import org.springframework.http.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/imports")
@PreAuthorize("isAuthenticated()")
class ImportController {
    private final ImportService service;

    ImportController(ImportService service) {
        this.service = service;
    }

    @GetMapping("/defs")
    @Operation(summary = "当前操作人有权使用的导入定义")
    List<ImportService.ImportDefinitionView> definitions() {
        return service.definitions();
    }

    @GetMapping("/defs/{code}/template")
    @Operation(summary = "下载带必填标记、字典下拉及说明的 XLSX 模板")
    ResponseEntity<byte[]> template(
            @PathVariable String code, @RequestParam Map<String, String> params) {
        return workbook(
                service.template(code, new LinkedHashMap<>(params)), "import-template.xlsx");
    }

    @PostMapping("/jobs")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "使用本人上传的源工作簿及附件执行全量预校验")
    ImportJobView create(@Valid @RequestBody CreateJob request) {
        return service.create(
                request.defCode(), request.params(), request.sourceFileId(), request.attachments());
    }

    @GetMapping("/jobs/{id}")
    @Operation(summary = "读取本人导入任务、错误统计和前 100 行预览")
    ImportJobView job(@PathVariable UUID id) {
        return service.job(id);
    }

    @PostMapping("/jobs/{id}/actions/submit-review")
    @Operation(summary = "按原预览和当前范围提交主档核对，不直接写入")
    List<UUID> submitImportReview(@PathVariable UUID id, @Valid @RequestBody Confirm request) {
        return service.submitMasterReview(id, request.version());
    }

    @PostMapping("/jobs/{id}/actions/confirm")
    @Operation(summary = "重新验证权限并按 500 行事务确认导入")
    ImportJobView confirm(@PathVariable UUID id, @Valid @RequestBody Confirm request) {
        return service.confirm(id, request.version());
    }

    @GetMapping("/jobs/{id}/errors")
    @Operation(summary = "下载本人任务错误工作簿，逐行附错误原因")
    ResponseEntity<byte[]> errors(@PathVariable UUID id) {
        var file = service.errors(id);
        return workbook(file.content(), "import-errors.xlsx");
    }

    private ResponseEntity<byte[]> workbook(byte[] bytes, String name) {
        return ResponseEntity.ok()
                .contentType(
                        MediaType.parseMediaType(
                                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + name + "\"")
                .body(bytes);
    }

    @io.swagger.v3.oas.annotations.media.Schema(name = "ImportJobCreateRequest")
    record CreateJob(
            @NotBlank String defCode,
            @NotNull UUID sourceFileId,
            @NotNull Map<String, Object> params,
            @NotNull List<@Valid ImportAttachment> attachments) {}

    @io.swagger.v3.oas.annotations.media.Schema(name = "ImportConfirmRequest")
    record Confirm(@Min(0) int version) {}
}
