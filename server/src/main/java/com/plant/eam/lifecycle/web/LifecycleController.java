package com.plant.eam.lifecycle.web;

import com.plant.eam.lifecycle.api.DocLinkView;
import com.plant.eam.lifecycle.api.DocRef;
import com.plant.eam.lifecycle.api.DocTypeUpdate;
import com.plant.eam.lifecycle.api.DocTypeView;
import com.plant.eam.lifecycle.api.LinkType;
import com.plant.eam.lifecycle.api.StateLogEntry;
import com.plant.eam.lifecycle.api.TodoItem;
import com.plant.eam.lifecycle.app.DocLinkService;
import com.plant.eam.lifecycle.app.DocTypeService;
import com.plant.eam.lifecycle.app.LifecycleQueryService;
import com.plant.eam.lifecycle.app.LifecycleTodoService;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Validated
@RequestMapping("/api/v1/lifecycle")
public class LifecycleController {

    private final LifecycleTodoService todoService;
    private final LifecycleQueryService queryService;
    private final DocLinkService docLinkService;
    private final DocTypeService docTypeService;

    public LifecycleController(
            LifecycleTodoService todoService,
            LifecycleQueryService queryService,
            DocLinkService docLinkService,
            DocTypeService docTypeService) {
        this.todoService = todoService;
        this.queryService = queryService;
        this.docLinkService = docLinkService;
        this.docTypeService = docTypeService;
    }

    @GetMapping("/todos")
    @PreAuthorize("isAuthenticated()")
    @Operation(operationId = "lifecycle_todos_list", summary = "汇总当前用户待办")
    public List<TodoItem> todos(@RequestParam @Min(0) int limit) {
        return todoService.list(limit);
    }

    @GetMapping("/todos/count")
    @PreAuthorize("isAuthenticated()")
    @Operation(operationId = "lifecycle_todos_count", summary = "查询当前用户各类待办数量")
    public Map<String, Integer> todoCounts() {
        return todoService.counts();
    }

    @GetMapping("/state-logs")
    @PreAuthorize("isAuthenticated()")
    @Operation(operationId = "lifecycle_state_logs_list", summary = "查询单据状态时间线")
    public List<StateLogEntry> stateLogs(
            @RequestParam @NotBlank @Size(max = 40) String docType, @RequestParam UUID docId) {
        return queryService.stateLogs(docType, docId);
    }

    @GetMapping("/links")
    @PreAuthorize("isAuthenticated()")
    @Operation(operationId = "lifecycle_links_list", summary = "查询单据关联及摘要")
    public List<DocLinkView> links(
            @RequestParam @NotBlank @Size(max = 40) String docType, @RequestParam UUID docId) {
        return docLinkService.views(docType, docId);
    }

    @PostMapping("/links")
    @PreAuthorize("isAuthenticated()")
    @Operation(operationId = "lifecycle_links_create", summary = "建立单据关联")
    public ResponseEntity<Void> link(@Valid @RequestBody LinkCreateRequest request) {
        docLinkService.link(
                new DocRef(request.fromType(), request.fromId(), null),
                new DocRef(request.toType(), request.toId(), null),
                request.linkType());
        return ResponseEntity.status(HttpStatus.CREATED).build();
    }

    @PostMapping("/links/{id}/actions/remove")
    @PreAuthorize("hasAuthority('sys:link:remove')")
    @Operation(operationId = "lifecycle_links_remove", summary = "解除单据关联并保留历史")
    public ResponseEntity<Void> removeLink(
            @PathVariable UUID id, @Valid @RequestBody LinkRemovalRequest request) {
        docLinkService.remove(id, request.reason());
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/doc-types")
    @PreAuthorize("hasAuthority('sys:config:view')")
    @Operation(operationId = "lifecycle_doc_types_list", summary = "查询单据类型目录")
    public List<DocTypeView> docTypes() {
        return docTypeService.list();
    }

    @PutMapping("/doc-types/{code}")
    @PreAuthorize("hasAuthority('sys:config:edit')")
    @Operation(operationId = "lifecycle_doc_types_update", summary = "修改单据类型配置")
    public DocTypeView updateDocType(
            @PathVariable @NotBlank @Size(max = 40) String code,
            @Valid @RequestBody DocTypeUpdateRequest request) {
        return docTypeService.update(
                code, new DocTypeUpdate(request.numberRuleCode(), request.extTemplateCode()));
    }

    public record LinkCreateRequest(
            @NotBlank @Size(max = 40) String fromType,
            @NotNull UUID fromId,
            @NotBlank @Size(max = 40) String toType,
            @NotNull UUID toId,
            @NotNull LinkType linkType) {}

    public record LinkRemovalRequest(@NotBlank String reason) {}

    public record DocTypeUpdateRequest(
            @Size(max = 64) String numberRuleCode, @Size(max = 64) String extTemplateCode) {}
}
