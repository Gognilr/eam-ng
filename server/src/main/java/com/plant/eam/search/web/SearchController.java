package com.plant.eam.search.web;

import com.plant.eam.search.api.*;
import com.plant.eam.search.app.*;
import io.swagger.v3.oas.annotations.Operation;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/search")
@PreAuthorize("isAuthenticated()")
class SearchController {
    private final SearchService search;
    private final SearchRebuildCoordinator rebuild;

    SearchController(SearchService search, SearchRebuildCoordinator rebuild) {
        this.search = search;
        this.rebuild = rebuild;
    }

    @GetMapping
    @Operation(operationId = "search_query", summary = "中文全文检索；返回前复核当前来源权限和发布范围")
    SearchPage query(
            @RequestParam String q,
            @RequestParam(required = false) List<String> types,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return search.query(q, types, page, size);
    }

    @PostMapping("/admin/rebuild")
    @ResponseStatus(HttpStatus.ACCEPTED)
    @PreAuthorize("hasAuthority('sys:search:admin')")
    @Operation(operationId = "search_rebuild_create", summary = "异步重建来源快照索引，停用过期记录")
    SearchRebuildView create() {
        return rebuild.create();
    }

    @GetMapping("/admin/rebuilds/{id}")
    @PreAuthorize("hasAuthority('sys:search:admin')")
    @Operation(operationId = "search_rebuild_get", summary = "读取检索重建技术任务状态")
    SearchRebuildView job(@PathVariable UUID id) {
        return rebuild.job(id);
    }
}
