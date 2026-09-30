package com.plant.eam.print.web;

import com.plant.eam.print.api.*;
import com.plant.eam.print.app.*;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.*;
import org.springframework.http.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.ObjectMapper;

@RestController
@RequestMapping("/api/v1/print")
@PreAuthorize("isAuthenticated()")
class PrintController {
    private final PrintService print;
    private final PrintJobs jobs;
    private final ObjectMapper mapper;

    PrintController(PrintService print, PrintJobs jobs, ObjectMapper mapper) {
        this.print = print;
        this.jobs = jobs;
        this.mapper = mapper;
    }

    @GetMapping("/templates")
    @Operation(operationId = "print_template_list", summary = "查询某类单据可用的发布打印模板")
    List<PrintTemplateView> templates(@RequestParam(required = false) String docType) {
        return print.templates(docType, false);
    }

    @GetMapping("/render")
    @Operation(operationId = "print_render", summary = "校验单据读范围后渲染发布模板")
    ResponseEntity<String> render(@RequestParam String template, @RequestParam UUID docId) {
        var model = print.model(template, docId);
        return ResponseEntity.ok()
                .contentType(MediaType.TEXT_HTML)
                .header(
                        "Content-Security-Policy",
                        "default-src 'none'; img-src data:; style-src 'unsafe-inline'; sandbox")
                .body(
                        "<!doctype html><html><head><meta charset=\"utf-8\"><style>"
                                + model.css()
                                + "</style></head><body>"
                                + model.html()
                                + "</body></html>");
    }

    @PostMapping("/pdf")
    @ResponseStatus(HttpStatus.ACCEPTED)
    @Operation(operationId = "print_pdf_create", summary = "异步生成批量 PDF；任务和输出仅本人且全部单据仍可读时可见")
    PrintJobView pdf(@Valid @RequestBody PdfRequest request) {
        return jobs.create(request.template(), request.docIds());
    }

    @GetMapping("/jobs/{id}")
    @Operation(operationId = "print_job_get", summary = "读取本人批量 PDF 任务状态")
    PrintJobView job(@PathVariable UUID id) {
        return jobs.job(id);
    }

    @GetMapping("/admin/templates")
    @PreAuthorize("hasAuthority('sys:print:edit')")
    @Operation(operationId = "print_admin_template_list", summary = "查询全部打印模板")
    List<PrintTemplateView> adminTemplates(@RequestParam(required = false) String docType) {
        return print.templates(docType, true);
    }

    @GetMapping("/admin/templates/{id}")
    @PreAuthorize("hasAuthority('sys:print:edit')")
    @Operation(operationId = "print_admin_template_get", summary = "查询打印模板和版本")
    PrintTemplateView detail(@PathVariable UUID id) {
        return print.detail(id);
    }

    @PostMapping("/admin/templates")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('sys:print:edit')")
    @Operation(operationId = "print_admin_template_create", summary = "创建打印模板及首个草稿")
    PrintTemplateView create(@Valid @RequestBody CreateRequest request) {
        return print.create(
                request.code(),
                request.name(),
                request.docType(),
                request.paper(),
                request.orientation());
    }

    @PostMapping("/admin/templates/{id}/versions")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('sys:print:edit')")
    @Operation(operationId = "print_admin_version_create", summary = "从当前发布版建立后续草稿")
    PrintVersionView newDraft(@PathVariable UUID id) {
        return print.newDraft(id);
    }

    @PutMapping("/admin/versions/{id}")
    @PreAuthorize("hasAuthority('sys:print:edit')")
    @Operation(operationId = "print_admin_version_save", summary = "保存受限 HTML/CSS 或纵向字段布局草稿")
    PrintVersionView save(@PathVariable UUID id, @Valid @RequestBody SaveRequest request) {
        return print.save(
                id,
                request.version(),
                request.html(),
                request.css(),
                mapper.valueToTree(request.layout()),
                mapper.valueToTree(request.sampleModel()));
    }

    @PostMapping("/admin/versions/{id}/actions/publish")
    @PreAuthorize("hasAuthority('sys:print:edit')")
    @Operation(operationId = "print_admin_version_publish", summary = "乐观锁发布不可修改版本")
    PrintVersionView publish(@PathVariable UUID id, @Valid @RequestBody VersionRequest request) {
        return print.publish(id, request.version());
    }

    @GetMapping("/admin/versions/{id}/preview")
    @PreAuthorize("hasAuthority('sys:print:edit')")
    @Operation(operationId = "print_admin_version_preview", summary = "使用版本示例模型预览安全票面片段")
    HtmlResult preview(@PathVariable UUID id) {
        return new HtmlResult(print.preview(id));
    }

    @io.swagger.v3.oas.annotations.media.Schema(name = "PrintPdfRequest")
    record PdfRequest(@NotBlank String template, @NotEmpty List<@NotNull UUID> docIds) {}

    @io.swagger.v3.oas.annotations.media.Schema(name = "PrintTemplateCreateRequest")
    record CreateRequest(
            @NotBlank @Size(max = 64) String code,
            @NotBlank @Size(max = 100) String name,
            @NotBlank @Size(max = 40) String docType,
            @NotBlank String paper,
            @NotBlank String orientation) {}

    @io.swagger.v3.oas.annotations.media.Schema(name = "PrintVersionSaveRequest")
    record SaveRequest(
            @Min(0) int version,
            @NotNull String html,
            @NotNull String css,
            Map<String, Object> layout,
            Map<String, Object> sampleModel) {}

    @io.swagger.v3.oas.annotations.media.Schema(name = "PrintVersionRequest")
    record VersionRequest(@Min(0) int version) {}

    @io.swagger.v3.oas.annotations.media.Schema(name = "PrintHtmlResult")
    record HtmlResult(String html) {}
}
