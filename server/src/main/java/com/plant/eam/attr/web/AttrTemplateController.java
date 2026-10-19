package com.plant.eam.attr.web;

import com.plant.eam.attr.api.AttrTemplateDetail;
import com.plant.eam.attr.api.AttrTemplateSummary;
import com.plant.eam.attr.api.AttrVersionView;
import com.plant.eam.attr.api.FieldIndexEntry;
import com.plant.eam.attr.app.AttrTemplateCreationService;
import com.plant.eam.attr.app.AttrTemplateService;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.ObjectMapper;

@RestController
@RequestMapping("/api/v1/attr")
public class AttrTemplateController {

    private final AttrTemplateService templateService;
    private final AttrTemplateCreationService creation;
    private final ObjectMapper objectMapper;

    public AttrTemplateController(
            AttrTemplateService templateService,
            ObjectMapper objectMapper,
            AttrTemplateCreationService creation) {
        this.templateService = templateService;
        this.objectMapper = objectMapper;
        this.creation = creation;
    }

    @GetMapping("/templates")
    @PreAuthorize("hasAuthority('sys:attr:view')")
    @Operation(operationId = "attr_template_list", summary = "查询属性模板")
    public List<AttrTemplateSummary> templates() {
        return templateService.templates();
    }

    @GetMapping("/templates/{id}")
    @PreAuthorize("hasAuthority('sys:attr:view')")
    @Operation(operationId = "attr_template_get", summary = "查询属性模板及版本")
    public AttrTemplateDetail template(@PathVariable UUID id) {
        return templateService.detail(id);
    }

    @PostMapping("/templates")
    @org.springframework.web.bind.annotation.ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('sys:attr:edit')")
    @Operation(operationId = "attr_template_create", summary = "创建属性模板及首个草稿版本")
    public ResponseEntity<AttrTemplateDetail> create(
            @Valid @RequestBody TemplateCreateRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(
                        creation.create(
                                request.code(),
                                request.name(),
                                request.targetKind(),
                                request.targetRef(),
                                request.description(),
                                objectMapper.valueToTree(request.definition())));
    }

    @PostMapping("/templates/{id}/versions")
    @PreAuthorize("hasAuthority('sys:attr:edit')")
    @Operation(operationId = "attr_template_version_create", summary = "从当前发布版本创建草稿")
    public ResponseEntity<AttrVersionView> createVersion(
            @PathVariable UUID id, @Valid @RequestBody NewVersionRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(templateService.createDraft(id, request.changeNote()));
    }

    @PutMapping("/versions/{id}")
    @PreAuthorize("hasAuthority('sys:attr:edit')")
    @Operation(operationId = "attr_template_version_update", summary = "修改属性模板草稿")
    public AttrVersionView updateVersion(
            @PathVariable UUID id, @Valid @RequestBody UpdateVersionRequest request) {
        return templateService.updateDraft(
                id,
                objectMapper.valueToTree(request.definition()),
                request.changeNote(),
                request.version());
    }

    @PostMapping("/versions/{id}/actions/publish")
    @PreAuthorize("hasAuthority('sys:attr:publish')")
    @Operation(operationId = "attr_template_version_publish", summary = "发布属性模板版本")
    public AttrVersionView publish(
            @PathVariable UUID id, @Valid @RequestBody PublishVersionRequest request) {
        return templateService.publish(id, request.version());
    }

    @GetMapping("/fields")
    @Operation(operationId = "attr_fields_list", summary = "查询目标对象的已发布属性字段")
    public List<FieldIndexEntry> fields(
            @RequestParam String targetKind, @RequestParam(required = false) String targetRef) {
        return templateService.fields(targetKind, targetRef);
    }

    public record TemplateCreateRequest(
            @NotBlank @Size(max = 64) String code,
            @NotBlank @Size(max = 100) String name,
            @NotBlank @Size(max = 20) String targetKind,
            @io.swagger.v3.oas.annotations.media.Schema(
                            description = "EQUIP_CLASS新精确绑定填写真实叶分类UUID；不填为通用模板，其他目标种类沿各自约定")
                    @Size(max = 64)
                    String targetRef,
            @Size(max = 300) String description,
            @NotNull Map<String, Object> definition) {}

    public record NewVersionRequest(@Size(max = 500) String changeNote) {}

    public record UpdateVersionRequest(
            @NotNull Map<String, Object> definition,
            @Size(max = 500) String changeNote,
            @NotNull Long version) {}

    public record PublishVersionRequest(@NotNull Long version) {}
}
