package com.plant.eam.config.web;

import com.plant.eam.config.api.DictionaryTypeView;
import com.plant.eam.config.app.DictionaryService;
import io.swagger.v3.oas.annotations.Operation;
import java.util.List;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

@RestController
@RequestMapping("/api/v1/config")
public class DictionaryController {

    private final DictionaryService dictionaryService;

    public DictionaryController(DictionaryService dictionaryService) {
        this.dictionaryService = dictionaryService;
    }

    @GetMapping("/dicts")
    @Operation(operationId = "config_dict_list", summary = "读取启用的字典及字典项")
    public ResponseEntity<List<DictionaryTypeView>> all() {
        List<DictionaryTypeView> dictionaries = dictionaryService.all();
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noCache())
                .eTag(dictionaryService.etag(dictionaries))
                .body(dictionaries);
    }

    @GetMapping("/dict-types/{code}/items")
    @PreAuthorize("hasAuthority('sys:dict:edit')")
    @Operation(operationId = "config_dictItem_list", summary = "读取字典项")
    public List<DictionaryItemResponse> items(@PathVariable String code) {
        return dictionaryService.items(code).stream().map(DictionaryController::response).toList();
    }

    @PostMapping("/dict-types/{code}/items")
    @PreAuthorize("hasAuthority('sys:dict:edit')")
    @Operation(operationId = "config_dictItem_create", summary = "新增字典项")
    public ResponseEntity<?> create(
            @PathVariable String code, @RequestBody CreateDictionaryItemRequest request) {
        var created =
                dictionaryService.create(
                        code,
                        new DictionaryService.CreateDictionaryItemCommand(
                                request.code(),
                                request.name(),
                                request.parentCode(),
                                request.sort(),
                                request.color(),
                                request.extra(),
                                request.remark()));
        return ResponseEntity.created(
                        ServletUriComponentsBuilder.fromCurrentRequest()
                                .path("/{itemCode}")
                                .buildAndExpand(created.code())
                                .toUri())
                .body(response(created));
    }

    @PutMapping("/dict-types/{code}/items/{itemCode}")
    @PreAuthorize("hasAuthority('sys:dict:edit')")
    @Operation(operationId = "config_dictItem_update", summary = "修改字典项")
    public DictionaryItemResponse update(
            @PathVariable String code,
            @PathVariable String itemCode,
            @RequestBody UpdateDictionaryItemRequest request) {
        return response(
                dictionaryService.update(
                        code,
                        itemCode,
                        new DictionaryService.UpdateDictionaryItemCommand(
                                request.name(),
                                request.parentCode(),
                                request.sort(),
                                request.color(),
                                request.extra(),
                                request.enabled(),
                                request.remark(),
                                request.version())));
    }

    @DeleteMapping("/dict-types/{code}/items/{itemCode}")
    @PreAuthorize("hasAuthority('sys:dict:edit')")
    @Operation(operationId = "config_dictItem_disable", summary = "逻辑停用字典项")
    public ResponseEntity<Void> disable(@PathVariable String code, @PathVariable String itemCode) {
        dictionaryService.disable(code, itemCode);
        return ResponseEntity.noContent().build();
    }

    private static DictionaryItemResponse response(DictionaryService.DictionaryItemRecord item) {
        return new DictionaryItemResponse(
                item.code(),
                item.name(),
                item.parentCode(),
                item.sort(),
                item.color(),
                item.extra(),
                item.builtin(),
                item.enabled(),
                item.remark(),
                item.syncSeq(),
                item.version());
    }

    public record CreateDictionaryItemRequest(
            String code,
            String name,
            String parentCode,
            Integer sort,
            String color,
            java.util.Map<String, Object> extra,
            String remark) {}

    public record UpdateDictionaryItemRequest(
            String name,
            String parentCode,
            Integer sort,
            String color,
            java.util.Map<String, Object> extra,
            Boolean enabled,
            String remark,
            Long version) {}

    public record DictionaryItemResponse(
            String code,
            String name,
            String parentCode,
            int sort,
            String color,
            java.util.Map<String, Object> extra,
            boolean builtin,
            boolean enabled,
            String remark,
            long syncSeq,
            long version) {}
}
